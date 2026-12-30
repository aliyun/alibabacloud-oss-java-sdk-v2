package com.aliyun.sdk.service.oss2.encryption;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OperationOptions;
import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoCipher;
import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoScheme;
import com.aliyun.sdk.service.oss2.encryption.crypto.GcmCryptoScheme;
import com.aliyun.sdk.service.oss2.encryption.internal.AesCtrContentCipherBuilder;
import com.aliyun.sdk.service.oss2.encryption.internal.CipherBinaryData;
import com.aliyun.sdk.service.oss2.encryption.internal.CryptoHeaders;
import com.aliyun.sdk.service.oss2.encryption.internal.CryptoUtils;
import com.aliyun.sdk.service.oss2.encryption.internal.GcmContentCipher;
import com.aliyun.sdk.service.oss2.encryption.internal.GcmContentCipherBuilder;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.transport.Abortable;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import com.aliyun.sdk.service.oss2.utils.Base64Utils;
import com.aliyun.sdk.service.oss2.utils.IOUtils;
import com.aliyun.sdk.service.oss2.utils.MapUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OSS client wrapper that transparently encrypts uploads and decrypts downloads.
 * AES-256-CTR supports range reads and multipart uploads. AES-256-GCM supports authenticated full-object
 * downloads, opt-in unauthenticated synchronous range reads, and sequential multipart uploads.
 * <p>
 * For multipart uploads, pass the encryption context returned by {@link #initiateMultipartUpload}
 * to {@link #uploadPart}. Use the same client instance for the entire GCM multipart upload.
 * <p>
 * For operations not directly supported, use {@link #unwrap()} to access the inner OSSClient.
 */
public final class OSSEncryptionClient implements AutoCloseable {

    private static final Pattern GCM_REQUEST_RANGE = Pattern.compile("bytes=([0-9]+)-([0-9]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern GCM_RESPONSE_RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)", Pattern.CASE_INSENSITIVE);

    private final OSSClient innerClient;
    private final ContentCipherBuilder cipherBuilder;
    private final boolean gcm;
    private final boolean gcmCommitment;
    private final long bufferSize;
    private final boolean postDownloadAuthentication;
    private final boolean unauthenticatedGcmRangeReads;
    private final Map<String, GcmUpload> gcmUploads = new ConcurrentHashMap<>();
    private boolean closed;

    public OSSEncryptionClient(OSSClient innerClient, EncryptionConfiguration encryptionConfig) {
        this.innerClient = Objects.requireNonNull(innerClient, "innerClient");
        Objects.requireNonNull(encryptionConfig, "encryptionConfig");
        CryptoConfiguration cryptoConfig = encryptionConfig.cryptoConfig() != null
                ? encryptionConfig.cryptoConfig()
                : CryptoConfiguration.DEFAULT;
        this.gcm = encryptionConfig.algorithm().isGcm();
        this.gcmCommitment = encryptionConfig.algorithm() == ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT;
        this.bufferSize = encryptionConfig.bufferSize();
        this.postDownloadAuthentication = gcm && encryptionConfig.postDownloadAuthentication();
        this.unauthenticatedGcmRangeReads = gcm && encryptionConfig.unauthenticatedGcmRangeReads();
        this.cipherBuilder = gcm
                ? new GcmContentCipherBuilder(encryptionConfig.masterCipher(), cryptoConfig, gcmCommitment)
                : new AesCtrContentCipherBuilder(encryptionConfig.masterCipher(), cryptoConfig);
    }

    /** Returns the underlying synchronous client for operations that bypass encryption. */
    public OSSClient unwrap() {
        return innerClient;
    }

    @Override
    public void close() throws Exception {
        synchronized (gcmUploads) {
            closed = true;
            gcmUploads.values().forEach(GcmUpload::invalidate);
            gcmUploads.clear();
        }
        innerClient.close();
    }

    // ==================== putObject ====================

    public PutObjectResult putObject(PutObjectRequest request) {
        return putObject(request, OperationOptions.defaults());
    }

    public PutObjectResult putObject(PutObjectRequest request, OperationOptions options) {
        if (gcm) {
            return putGcmObject(request, options);
        }
        // 1. Create encrypting ContentCipher with fresh key material
        ContentCipher cc = cipherBuilder.create();

        // 2. Get plaintext length (AES-CTR preserves length, so encrypted length == plain length)
        BinaryData body = request.body();
        Long plainLen = body != null ? body.getLength() : null;

        // 3. Build crypto metadata headers
        Map<String, String> cryptoMeta = buildCryptoHeaders(cc.getCipherData(), plainLen, null, null);

        // 4. Merge with existing metadata
        Map<String, String> mergedMeta = MapUtils.caseInsensitiveMap();
        if (request.metadata() != null) {
            mergedMeta.putAll(request.metadata());
        }
        mergedMeta.putAll(cryptoMeta);

        // 5. Wrap body with streaming encryption (supports replayability)
        BinaryData encryptedBody = body != null ? new CipherBinaryData(body, cc) : null;

        // 6. Build encrypted request and delegate
        PutObjectRequest encReq = request.toBuilder()
                .body(encryptedBody)
                .metadata(mergedMeta)
                .build();

        return innerClient.putObject(encReq, options);
    }

    // ==================== getObject ====================

    public GetObjectResult getObject(GetObjectRequest request) {
        return getObject(request, OperationOptions.defaults());
    }

    public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
        if (gcm) {
            return getGcmObject(request, options);
        }
        // 1. Parse and align range
        String originalRange = request.range();
        long[] range = CryptoUtils.parseRange(originalRange);
        long alignedStart = 0;
        long discardCount = 0;

        GetObjectRequest adjustedRequest = request;
        if (range != null && range[0] >= 0) {
            long[] cryptoRange = CryptoUtils.calcCryptoRange(range);
            alignedStart = cryptoRange[0];
            discardCount = range[0] - alignedStart;

            // Build adjusted range string
            String newRange = "bytes=" + alignedStart + "-";
            if (range[1] >= 0) {
                newRange += range[1];
            }
            adjustedRequest = request.toBuilder().range(newRange).build();
        }

        // 2. Delegate to inner client
        GetObjectResult result = innerClient.getObject(adjustedRequest, options);

        // 3. Check if response has encryption info
        Map<String, String> headers = result.headers();
        String algorithm = headers.get(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG);
        if (algorithm != null && !CryptoScheme.AES_CTR.getContentCipherAlgorithm().equals(algorithm)) {
            UnsupportedOperationException failure = new UnsupportedOperationException(
                    "Object content encryption does not match AES-CTR: " + algorithm);
            try (InputStream ignored = result.body()) {
                throw failure;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        if (!CryptoUtils.hasEncryptionInfo(headers)) {
            return result;
        }

        // 4. Parse envelope and create decrypting ContentCipher
        Envelope envelope = Envelope.fromHeaders(headers);
        ContentCipher cc = cipherBuilder.fromEnvelope(envelope);

        // 5. Seek to aligned position for range get
        if (alignedStart > 0) {
            cc.seekTo(alignedStart);
        }

        // 6. Wrap body with decrypting stream
        InputStream decryptedStream = cc.decryptContent(result.body());

        // 7. Build result with decrypted body; skip alignment bytes and adjust headers if needed
        GetObjectResult.Builder builder = result.toBuilder().innerBody(decryptedStream);

        if (discardCount > 0) {
            // Skip discarded alignment bytes
            try {
                IOUtils.skipFully(decryptedStream, discardCount);
            } catch (IOException e) {
                throw new RuntimeException("Failed to skip discarded bytes", e);
            }

            // Adjust Content-Length and Content-Range to reflect actual decrypted content
            // (after discarding alignment bytes). Mirrors the C++ SDK's overwriteRange logic.
            Map<String, String> adjustedHeaders = MapUtils.caseInsensitiveMap();
            adjustedHeaders.putAll(result.headers());

            String contentLength = adjustedHeaders.get("Content-Length");
            if (contentLength != null) {
                try {
                    long len = Long.parseLong(contentLength);
                    adjustedHeaders.put("Content-Length", String.valueOf(len - discardCount));
                } catch (NumberFormatException ignored) {
                }
            }

            String contentRange = adjustedHeaders.get("Content-Range");
            if (contentRange != null) {
                String adjusted = CryptoUtils.adjustContentRange(contentRange, discardCount);
                if (adjusted != null) {
                    adjustedHeaders.put("Content-Range", adjusted);
                }
            }

            builder.headers(adjustedHeaders);
        }

        return builder.build();
    }

    // ==================== initiateMultipartUpload ====================

    /**
     * Initiates an encrypted multipart upload.
     * <p>
     * The returned result contains both the standard {@code uploadId} and a
     * {@link InitiateMultipartUploadResult.CSEContext} (via {@link InitiateMultipartUploadResult#cseContext()})
     * that must be passed to subsequent {@link #uploadPart} calls.
     *
     * @param request  the initiate request; csePartSize and cseDataSize are read from the request
     * @param options  operation options
     * @return the result containing the uploadId and encryption context
     */
    public InitiateMultipartUploadResult initiateMultipartUpload(
            InitiateMultipartUploadRequest request, OperationOptions options) {
        if (gcm) {
            return initiateGcmUpload(request, options);
        }
        Long partSize = request.csePartSize();
        Long dataSize = request.cseDataSize();

        if (partSize == null || dataSize == null) {
            throw new IllegalArgumentException("csePartSize and cseDataSize are required for encrypted multipart upload");
        }
        if (partSize <= 0 || partSize % CryptoScheme.BLOCK_SIZE != 0) {
            throw new IllegalArgumentException(
                    "csePartSize must be a positive multiple of " + CryptoScheme.BLOCK_SIZE + " bytes");
        }

        // 1. Create encrypting ContentCipher with fresh key material
        ContentCipher cc = cipherBuilder.create();

        // 2. Build crypto metadata with part size and data size
        Map<String, String> cryptoMeta = buildCryptoHeaders(cc.getCipherData(), (Long) null, partSize, dataSize);

        // 3. Merge with existing metadata
        Map<String, String> mergedMeta = MapUtils.caseInsensitiveMap();
        if (request.metadata() != null) {
            mergedMeta.putAll(request.metadata());
        }
        mergedMeta.putAll(cryptoMeta);

        // 4. Build request and delegate
        InitiateMultipartUploadRequest encReq = request.toBuilder()
                .metadata(mergedMeta)
                .build();

        InitiateMultipartUploadResult result = innerClient.initiateMultipartUpload(encReq, options);

        // 5. Attach encryption context to result (no client-side state)
        InitiateMultipartUploadResult.CSEContext ctx =
                new InitiateMultipartUploadResult.CSEContext(partSize, dataSize, cc);
        return result.toBuilder().cseContext(ctx).build();
    }

    public InitiateMultipartUploadResult initiateMultipartUpload(InitiateMultipartUploadRequest request) {
        return initiateMultipartUpload(request, OperationOptions.defaults());
    }

    // ==================== uploadPart ====================

    /**
     * Encrypts and uploads a single part using the encryption context from
     * {@link #initiateMultipartUpload}.
     *
     * @param ctx     the encryption context returned by initiateMultipartUpload
     * @param request the upload part request
     * @param options operation options
     * @return the upload part result
     */
    public UploadPartResult uploadPart(InitiateMultipartUploadResult.CSEContext ctx,
                                       UploadPartRequest request, OperationOptions options) {
        if (gcm) {
            return uploadGcmPart(ctx, request, options);
        }
        validateCSEContext(ctx);

        BinaryData body = request.body();
        long offset = (request.partNumber() - 1) * ctx.partSize();
        ContentCipher baseCipher = (ContentCipher) ctx.contentCipher();

        // Wrap body with streaming encryption using CipherBinaryData with offset.
        // Each toStream() call clones the base cipher and seeks to the correct part offset.
        BinaryData encryptedBody = new CipherBinaryData(body, baseCipher, offset);

        // Build encrypted request and delegate
        UploadPartRequest encReq = request.toBuilder()
                .body(encryptedBody)
                .build();

        return innerClient.uploadPart(encReq, options);
    }

    public UploadPartResult uploadPart(InitiateMultipartUploadResult.CSEContext ctx, UploadPartRequest request) {
        return uploadPart(ctx, request, OperationOptions.defaults());
    }

    // ==================== completeMultipartUpload ====================

    public CompleteMultipartUploadResult completeMultipartUpload(
            CompleteMultipartUploadRequest request, OperationOptions options) {
        if (!gcm) {
            return innerClient.completeMultipartUpload(request, options);
        }
        OSSClient client = unwrap();
        validateGcmComplete(request);
        GcmUpload upload = findGcmUpload(request.uploadId(), request.bucket(), request.key());
        CompleteMultipartUploadRequest checked = prepareGcmComplete(request, upload);
        try {
            return client.completeMultipartUpload(checked, singleAttempt(options));
        } finally {
            removeGcmUpload(request.uploadId(), upload);
        }
    }

    public CompleteMultipartUploadResult completeMultipartUpload(CompleteMultipartUploadRequest request) {
        return completeMultipartUpload(request, OperationOptions.defaults());
    }

    // ==================== abortMultipartUpload ====================

    public AbortMultipartUploadResult abortMultipartUpload(
            AbortMultipartUploadRequest request, OperationOptions options) {
        OSSClient client = unwrap();
        GcmUpload upload = gcm && request.uploadId() != null ? gcmUploads.get(request.uploadId()) : null;
        if (upload == null) {
            return client.abortMultipartUpload(request, options);
        }
        upload.requireObject(request.bucket(), request.key());
        upload.beginAbort();
        try {
            return client.abortMultipartUpload(request, options);
        } finally {
            upload.invalidate();
            gcmUploads.remove(request.uploadId(), upload);
        }
    }

    public AbortMultipartUploadResult abortMultipartUpload(AbortMultipartUploadRequest request) {
        return abortMultipartUpload(request, OperationOptions.defaults());
    }

    // ==================== listParts ====================

    public ListPartsResult listParts(ListPartsRequest request, OperationOptions options) {
        return unwrap().listParts(request, options);
    }

    public ListPartsResult listParts(ListPartsRequest request) {
        return listParts(request, OperationOptions.defaults());
    }

    // ==================== headObject ====================

    public HeadObjectResult headObject(HeadObjectRequest request) {
        return headObject(request, OperationOptions.defaults());
    }

    public HeadObjectResult headObject(HeadObjectRequest request, OperationOptions options) {
        return unwrap().headObject(request, options);
    }

    // ==================== getObjectMeta ====================

    public GetObjectMetaResult getObjectMeta(GetObjectMetaRequest request) {
        return getObjectMeta(request, OperationOptions.defaults());
    }

    public GetObjectMetaResult getObjectMeta(GetObjectMetaRequest request, OperationOptions options) {
        return unwrap().getObjectMeta(request, options);
    }

    private static void closeQuietly(AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception ignored) {
            // Preserve the original failure or cancellation.
        }
    }

    // ==================== Private helpers ====================

    private static final class GcmBody<T> {
        final T request;
        final GcmContentCipher.UploadStream stream;

        GcmBody(T request, GcmContentCipher.UploadStream stream) {
            this.request = request;
            this.stream = stream;
        }
    }

    private PutObjectResult putGcmObject(PutObjectRequest request, OperationOptions options) {
        OSSClient client = unwrap();
        GcmBody<PutObjectRequest> prepared = prepareGcmPut(request);
        try (GcmContentCipher.UploadStream stream = prepared.stream) {
            PutObjectResult result = client.putObject(prepared.request, singleAttempt(options));
            stream.requireFullyConsumed();
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to close GCM upload body", e);
        }
    }

    private GcmBody<PutObjectRequest> prepareGcmPut(PutObjectRequest request) {
        rejectGcmMd5(request);
        rejectGcmMetadata(request);
        BinaryData body = request.body();
        long length = gcmInputLength(body, request.headers());
        if (length > Integer.MAX_VALUE - GcmCryptoScheme.GCM_TAG_LENGTH) {
            throw new IllegalArgumentException("GCM object is too large for PutObject; use multipart upload");
        }
        GcmContentCipher cipher = (GcmContentCipher) cipherBuilder.create();
        Map<String, String> metadata = gcmMetadata(cipher, length, null);
        CryptoCipher encryptor = cipher.beginUpload();
        GcmContentCipher.UploadStream stream = new GcmContentCipher.UploadStream(
                body == null ? new ByteArrayInputStream(new byte[0]) : body.toStream(), encryptor, length, true);
        try {
            return new GcmBody<>(request.toBuilder().metadata(metadata).contentLength((int) stream.encryptedLength())
                    .body(BinaryData.fromStream(stream, stream.encryptedLength())).build(), stream);
        } catch (RuntimeException | Error failure) {
            closeQuietly(stream);
            throw failure;
        }
    }

    private static void rejectGcmMd5(RequestModel request) {
        if (request.headers().keySet().stream().anyMatch("Content-MD5"::equalsIgnoreCase)) {
            throw new UnsupportedOperationException("GCM does not accept a caller-supplied Content-MD5");
        }
    }

    private static void rejectGcmMetadata(RequestModel request) {
        for (String header : request.headers().keySet()) {
            if (header.toLowerCase(Locale.ROOT).startsWith("x-oss-meta-client-side-encryption-")) {
                throw new IllegalArgumentException("Client-side encryption metadata is reserved: " + header);
            }
        }
    }

    private Map<String, String> gcmMetadata(GcmContentCipher cipher, long length, Long partSize) {
        Map<String, String> metadata = buildCryptoHeaders(cipher.getCipherData(), length, partSize,
                partSize == null ? null : length);
        cipher.writeEnvelopeMetadata(metadata);
        return metadata;
    }

    private static OperationOptions singleAttempt(OperationOptions options) {
        OperationOptions.Builder builder = OperationOptions.newBuilder().retryMaxAttempts(1);
        if (options != null) {
            options.readWriteTimeout().ifPresent(builder::readWriteTimeout);
            options.authMethod().ifPresent(builder::authMethod);
        }
        return builder.build();
    }

    private static Long contentLength(Map<String, String> headers) {
        String value = headers.get("Content-Length");
        return value == null ? null : Long.valueOf(value);
    }

    private static long gcmInputLength(BinaryData body, Map<String, String> headers) {
        Long declared = contentLength(headers);
        Long actual = body == null ? Long.valueOf(0) : body.getLength();
        if (declared != null && actual != null && !declared.equals(actual)) {
            throw new IllegalArgumentException("Content-Length does not match the GCM upload body");
        }
        Long length = declared == null ? actual : declared;
        if (length == null) {
            throw new IllegalArgumentException("GCM upload requires a known Content-Length");
        }
        checkGcmUploadLength(length);
        return length;
    }

    private static void checkGcmUploadLength(long length) {
        if (length < 0 || length > GcmCryptoScheme.MAX_PLAINTEXT_LENGTH) {
            throw new IllegalArgumentException("Invalid plaintext length for AES-GCM upload");
        }
    }

    private GetObjectResult getGcmObject(GetObjectRequest request, OperationOptions options) {
        validateGcmGet(request, unauthenticatedGcmRangeReads);
        if (request.headers().containsKey("Range")) {
            return getGcmRange(request, options);
        }
        return decryptGcmObject(unwrap().getObject(request, options), postDownloadAuthentication);
    }

    private static void validateGcmGet(GetObjectRequest request, boolean allowRange) {
        if (request.parameters().containsKey("partNumber") || request.process() != null
                || request.dataConsumerSupplier() != null) {
            throw new UnsupportedOperationException("GCM GetObject requires an unprocessed object and no custom response consumer");
        }
        if (!allowRange && request.headers().containsKey("Range")) {
            throw new UnsupportedOperationException("GCM Range GET requires synchronous getObject with enableUnauthenticatedGcmRangeReads(true)");
        }
    }

    private GetObjectResult getGcmRange(GetObjectRequest request, OperationOptions options) {
        Matcher range = GCM_REQUEST_RANGE.matcher(Objects.toString(request.range(), ""));
        if (!range.matches()) {
            throw new IllegalArgumentException("GCM Range GET requires bytes=start-end or bytes=start-");
        }
        long start = Long.parseLong(range.group(1));
        long end = range.group(2).isEmpty() ? -1 : Long.parseLong(range.group(2));
        if (start >= GcmCryptoScheme.MAX_PLAINTEXT_LENGTH || (end != -1 && end < start)) {
            throw new IllegalArgumentException("Invalid GCM plaintext range");
        }
        long alignedStart = start - start % CryptoScheme.BLOCK_SIZE;
        long maxWireEnd = GcmCryptoScheme.MAX_PLAINTEXT_LENGTH + GcmCryptoScheme.GCM_TAG_LENGTH - 1;
        long wireEnd = end == -1 ? -1 : Math.min(end, maxWireEnd);
        GetObjectRequest adjusted = request.toBuilder()
                .range("bytes=" + alignedStart + "-" + (wireEnd == -1 ? "" : Long.toString(wireEnd)))
                .header("x-oss-range-behavior", "standard").build();
        GetObjectResult result = unwrap().getObject(adjusted, options);
        InputStream stream = result.body();
        try {
            Matcher contentRange = GCM_RESPONSE_RANGE.matcher(Objects.toString(result.contentRange(), ""));
            if (result.statusCode() != 206 || !contentRange.matches()) {
                throw new IllegalArgumentException("GCM Range GET requires a 206 response with a valid Content-Range");
            }
            long responseStart = Long.parseLong(contentRange.group(1));
            long responseEnd = Long.parseLong(contentRange.group(2));
            long wireTotal = Long.parseLong(contentRange.group(3));
            long expectedEnd = wireEnd == -1 ? wireTotal - 1 : Math.min(wireEnd, wireTotal - 1);
            Long wireLength = contentLength(result.headers());
            if (wireTotal < GcmCryptoScheme.GCM_TAG_LENGTH || wireTotal > maxWireEnd + 1
                    || responseStart != alignedStart || responseEnd != expectedEnd || responseEnd < responseStart
                    || wireLength == null || wireLength != responseEnd - responseStart + 1) {
                throw new IllegalArgumentException("GCM Range GET response does not match its requested range");
            }
            long plaintextTotal = wireTotal - GcmCryptoScheme.GCM_TAG_LENGTH;
            if (start >= plaintextTotal) {
                throw new IllegalArgumentException("GCM plaintext range starts beyond the end of the object");
            }
            Envelope envelope = readGcmEnvelope(result.headers());
            if (envelope.unencryptedContentLength() == null) {
                throw new IllegalArgumentException("GCM Range GET requires plaintext length metadata");
            }
            validateGcmPlaintextLength(envelope, plaintextTotal);
            if (stream == null) {
                throw new IllegalStateException("Missing GCM response body");
            }
            long plaintextEnd = Math.min(responseEnd, plaintextTotal - 1);
            long plaintextLength = plaintextEnd - start + 1;
            GcmContentCipher cipher = (GcmContentCipher) cipherBuilder.fromEnvelope(envelope);
            InputStream body = cipher.openUnauthenticatedRange(stream, alignedStart, (int) (start - alignedStart),
                    plaintextLength, responseEnd > plaintextEnd);
            Map<String, String> headers = MapUtils.caseInsensitiveMap();
            headers.putAll(result.headers());
            headers.put("Content-Length", Long.toString(plaintextLength));
            headers.put("Content-Range", "bytes " + start + "-" + plaintextEnd + "/" + plaintextTotal);
            return result.toBuilder().headers(headers).innerBody(body).build();
        } catch (RuntimeException | Error failure) {
            abandonGcmBody(stream, failure);
            throw failure;
        }
    }

    private GetObjectResult decryptGcmObject(GetObjectResult result, boolean post) {
        InputStream stream = result.body();
        boolean bodyConsumed = false;
        try {
            Map<String, String> headers = result.headers();
            if (result.statusCode() == 206 || result.contentRange() != null) {
                throw new UnsupportedOperationException("GCM GetObject does not support partial responses");
            }
            Envelope envelope = readGcmEnvelope(headers);
            Long wireLength = contentLength(headers);
            if (wireLength == null) {
                throw new IllegalArgumentException("GCM GetObject requires Content-Length");
            }
            if (!post && wireLength > bufferSize) {
                int mib = 1024 * 1024;
                String size = bufferSize % mib == 0 ? (bufferSize / mib) + " MiB" : bufferSize + " bytes";
                throw new UnsupportedOperationException("GCM GetObject exceeds the configured buffer size of "
                        + size + "; use setBufferSize to change it");
            }
            if (wireLength < GcmCryptoScheme.GCM_TAG_LENGTH) {
                throw new IllegalArgumentException("GCM response body is too short");
            }
            long plaintextLength = wireLength - GcmCryptoScheme.GCM_TAG_LENGTH;
            if (stream == null) {
                throw new IllegalStateException("Missing GCM response body");
            }
            if (plaintextLength > GcmCryptoScheme.MAX_PLAINTEXT_LENGTH) {
                throw new IllegalArgumentException("Invalid GCM response length");
            }
            if (!post && wireLength > Integer.MAX_VALUE - 8L) {
                throw new UnsupportedOperationException("GCM GetObject exceeds the Java array capacity for buffered decryption");
            }
            GcmContentCipher cipher = null;
            if (gcmCommitment || post) {
                validateGcmPlaintextLength(envelope, plaintextLength);
                cipher = (GcmContentCipher) cipherBuilder.fromEnvelope(envelope);
            }
            if (post) {
                return withGcmBody(result, plaintextLength, cipher.openPostDownload(stream, plaintextLength));
            }
            byte[] ciphertext = readGcmBody(stream, wireLength.intValue());
            bodyConsumed = true;
            stream.close();
            if (cipher == null) {
                validateGcmPlaintextLength(envelope, plaintextLength);
                cipher = (GcmContentCipher) cipherBuilder.fromEnvelope(envelope);
            }
            // Verify the tag before returning any plaintext to the caller.
            byte[] plaintext = cipher.decryptBytes(ciphertext);
            if (plaintext.length != plaintextLength) {
                throw new IllegalStateException("Unexpected GCM plaintext length");
            }
            return withGcmBody(result, plaintextLength, new ByteArrayInputStream(plaintext));
        } catch (RuntimeException | Error failure) {
            if (!bodyConsumed) {
                abandonGcmBody(stream, failure);
            }
            throw failure;
        } catch (IOException failure) {
            if (!bodyConsumed) {
                abandonGcmBody(stream, failure);
            }
            throw new UncheckedIOException("Unable to read the GCM download body", failure);
        }
    }

    private Envelope readGcmEnvelope(Map<String, String> headers) {
        if (headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT)
                || headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_TAG)
                || headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID)
                || headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_KEY_COMMITMENT)) {
            throw new IllegalArgumentException("Unsupported GCM envelope metadata; use a format suffix and a tail tag");
        }
        Envelope envelope = Envelope.fromHeaders(headers);
        String format = envelope.format();
        boolean committed = CryptoHeaders.GCM_COMMIT_V2.equals(format);
        if (!committed && !CryptoHeaders.GCM_TAIL_V1.equals(format)) {
            throw new IllegalArgumentException("Unknown GCM envelope format: " + format);
        }
        if (gcmCommitment && !committed) {
            throw new IllegalArgumentException("GCM key commitment is required by the configured algorithm");
        }
        if (!gcmCommitment && committed) {
            throw new UnsupportedOperationException("Object requires AES-GCM with key commitment");
        }
        CipherMetadata metadata = cipherBuilder.getCipherMetadata();
        if (!metadata.cekAlgorithm().equals(envelope.cekAlg())) {
            throw new UnsupportedOperationException("Object content encryption does not match AES-GCM: "
                    + envelope.cekAlg());
        }
        if (!Objects.equals(metadata.wrapAlgorithm(), envelope.wrapAlg())) {
            throw new UnsupportedOperationException("Object key wrap algorithm does not match the configured MasterCipher");
        }
        return envelope;
    }

    private static void abandonGcmBody(InputStream stream, Throwable failure) {
        // Abort before close() so it does not drain the remaining response to reuse the connection.
        try (InputStream abandoned = stream) {
            if (abandoned instanceof Abortable) {
                ((Abortable) abandoned).abort();
            }
        } catch (Exception cleanup) {
            if (cleanup != failure) {
                failure.addSuppressed(cleanup);
            }
        }
    }

    private static void validateGcmPlaintextLength(Envelope envelope, long length) {
        if (envelope.unencryptedContentLength() != null
                && Long.parseLong(envelope.unencryptedContentLength()) != length) {
            throw new IllegalArgumentException("GCM response length does not match its declared length");
        }
    }

    private static GetObjectResult withGcmBody(GetObjectResult result, long plaintextLength, InputStream body) {
        Map<String, String> headers = MapUtils.caseInsensitiveMap();
        headers.putAll(result.headers());
        headers.put("Content-Length", Long.toString(plaintextLength));
        return result.toBuilder().headers(headers).innerBody(body).build();
    }

    private static byte[] readGcmBody(InputStream stream, int limit) throws IOException {
        byte[] buffer = new byte[Math.min(limit, 8192)];
        int length = 0;
        while (true) {
            if (length < buffer.length) {
                int count = stream.read(buffer, length, buffer.length - length);
                if (count < 0) {
                    break;
                }
                if (count > 0) {
                    length += count;
                    continue;
                }
            }
            int next = stream.read();
            if (next == -1) {
                break;
            }
            if (length == limit) {
                throw new IllegalArgumentException("GCM response body exceeds its declared Content-Length");
            }
            if (length == buffer.length) {
                buffer = Arrays.copyOf(buffer, (int) Math.min(limit, 2L * buffer.length));
            }
            buffer[length++] = (byte) next;
        }
        if (length != limit) {
            throw new IllegalArgumentException("GCM response body is shorter than its declared Content-Length");
        }
        return buffer;
    }

    private static final class GcmInitiate {
        final InitiateMultipartUploadRequest request;
        final GcmUpload upload;

        GcmInitiate(InitiateMultipartUploadRequest request, GcmUpload upload) {
            this.request = request;
            this.upload = upload;
        }
    }

    private InitiateMultipartUploadResult initiateGcmUpload(InitiateMultipartUploadRequest request,
                                                             OperationOptions options) {
        OSSClient client = unwrap();
        GcmInitiate prepared = prepareGcmInitiate(request);
        return registerGcmUpload(client.initiateMultipartUpload(prepared.request, singleAttempt(options)), prepared.upload);
    }

    private GcmInitiate prepareGcmInitiate(InitiateMultipartUploadRequest request) {
        rejectGcmMetadata(request);
        rejectGcmMd5(request);
        Long size = request.csePartSize();
        Long length = request.cseDataSize();
        if (size == null || length == null || size <= 0 || length <= 0) {
            throw new IllegalArgumentException("GCM multipart requires positive csePartSize and cseDataSize; use PutObject for empty objects");
        }
        checkGcmUploadLength(length);
        long count = 1 + (length - 1) / size;
        long lastLength = length - (count - 1) * size;
        long maxPartSize = 5L * 1024 * 1024 * 1024;
        if (count > 10_000 || lastLength + GcmCryptoScheme.GCM_TAG_LENGTH > maxPartSize
                || (count > 1 && (size < 100 * 1024 || size > maxPartSize || size % CryptoScheme.BLOCK_SIZE != 0))) {
            throw new IllegalArgumentException("Invalid GCM multipart size, alignment or part count");
        }
        GcmContentCipher cipher = (GcmContentCipher) cipherBuilder.create();
        GcmUpload upload = new GcmUpload(request.bucket(), request.key(), size, length, (int) count, cipher.beginUpload());
        return new GcmInitiate(request.toBuilder().metadata(gcmMetadata(cipher, length, size)).build(), upload);
    }

    private static String gcmUploadId(InitiateMultipartUploadResult result) {
        return result.initiateMultipartUpload() == null ? null : result.initiateMultipartUpload().uploadId();
    }

    private InitiateMultipartUploadResult registerGcmUpload(InitiateMultipartUploadResult result, GcmUpload upload) {
        String id = gcmUploadId(result);
        synchronized (gcmUploads) {
            if (closed || id == null || id.isEmpty() || gcmUploads.putIfAbsent(id, upload) != null) {
                upload.invalidate();
                throw new IllegalStateException("Could not register GCM multipart upload");
            }
        }
        return result.toBuilder().cseContext(new InitiateMultipartUploadResult.CSEContext(upload.partSize, upload.dataSize, upload)).build();
    }

    private UploadPartResult uploadGcmPart(InitiateMultipartUploadResult.CSEContext context,
                                           UploadPartRequest request, OperationOptions options) {
        OSSClient client = unwrap();
        GcmUpload upload = validateGcmPart(context, request);
        long length = gcmInputLength(request.body(), request.headers());
        CryptoCipher cipher = upload.beginPart(request.partNumber(), length);
        try {
            GcmBody<UploadPartRequest> prepared = prepareGcmPart(request, upload, cipher, length);
            UploadPartResult result;
            try (GcmContentCipher.UploadStream stream = prepared.stream) {
                result = client.uploadPart(prepared.request, singleAttempt(options));
                stream.requireFullyConsumed();
            }
            upload.finishPart(result.eTag());
            return result;
        } catch (IOException e) {
            upload.invalidate();
            throw new UncheckedIOException("Unable to close GCM part body", e);
        } catch (RuntimeException | Error e) {
            upload.invalidate();
            throw e;
        }
    }

    private GcmUpload validateGcmPart(InitiateMultipartUploadResult.CSEContext context, UploadPartRequest request) {
        rejectGcmMetadata(request);
        rejectGcmMd5(request);
        GcmUpload upload = findGcmUpload(request.uploadId(), request.bucket(), request.key());
        if (context == null || context.contentCipher() != upload
                || context.partSize() != upload.partSize || context.dataSize() != upload.dataSize) {
            throw new IllegalArgumentException("Invalid GCM multipart encryption context");
        }
        return upload;
    }

    private static GcmBody<UploadPartRequest> prepareGcmPart(UploadPartRequest request, GcmUpload upload,
                                                           CryptoCipher cipher, long length) {
        GcmContentCipher.UploadStream stream = new GcmContentCipher.UploadStream(request.body().toStream(),
                cipher, length, request.partNumber() == upload.partCount);
        try {
            return new GcmBody<>(request.toBuilder().contentLength(stream.encryptedLength())
                    .body(BinaryData.fromStream(stream, stream.encryptedLength())).build(), stream);
        } catch (RuntimeException | Error failure) {
            closeQuietly(stream);
            throw failure;
        }
    }

    private static void validateGcmComplete(CompleteMultipartUploadRequest request) {
        rejectGcmMd5(request);
        rejectGcmMetadata(request);
        if (request.completeAll() != null || request.completeMultipartUpload() == null
                || request.completeMultipartUpload().parts() == null) {
            throw new IllegalArgumentException("GCM requires the explicit multipart completion list");
        }
    }

    private static CompleteMultipartUploadRequest prepareGcmComplete(CompleteMultipartUploadRequest request, GcmUpload upload) {
        List<Part> parts = new ArrayList<>(request.completeMultipartUpload().parts());
        CompleteMultipartUploadRequest checked = request.toBuilder().completeMultipartUpload(
                CompleteMultipartUpload.newBuilder().parts(parts).build()).build();
        upload.beginComplete(parts);
        return checked;
    }

    private void removeGcmUpload(String id, GcmUpload upload) {
        if (upload != null) {
            upload.invalidate();
            if (id != null) {
                gcmUploads.remove(id, upload);
            }
        }
    }

    private GcmUpload findGcmUpload(String id, String bucket, String key) {
        GcmUpload upload = id == null ? null : gcmUploads.get(id);
        if (upload == null) {
            throw new IllegalArgumentException("Unknown GCM multipart upload ID");
        }
        upload.requireObject(bucket, key);
        return upload;
    }

    private static final class GcmUpload {
        private final String bucket;
        private final String key;
        private final long partSize;
        private final long dataSize;
        private final int partCount;
        private final List<String> etags = new ArrayList<>();
        private CryptoCipher cipher;
        private boolean busy;
        private boolean invalid;

        private GcmUpload(String bucket, String key, long partSize, long dataSize, int partCount, CryptoCipher cipher) {
            this.bucket = bucket;
            this.key = key;
            this.partSize = partSize;
            this.dataSize = dataSize;
            this.partCount = partCount;
            this.cipher = cipher;
        }

        private void requireObject(String bucket, String key) {
            if (!Objects.equals(this.bucket, bucket) || !Objects.equals(this.key, key)) {
                throw new IllegalArgumentException("GCM multipart request does not match the initiated object");
            }
        }

        private synchronized CryptoCipher beginPart(Long number, long length) {
            requireIdle();
            if (number == null || number != etags.size() + 1L || number > partCount) {
                throw new IllegalArgumentException("GCM parts must be uploaded once and in order");
            }
            long expected = number == partCount ? dataSize - (partCount - 1L) * partSize : partSize;
            if (length != expected) {
                throw new IllegalArgumentException("GCM part length does not match the initiated layout");
            }
            busy = true;
            return cipher;
        }

        private synchronized void finishPart(String etag) {
            if (invalid || etag == null || etag.isEmpty()) {
                throw new IllegalStateException("GCM part does not have a usable completion receipt");
            }
            etags.add(normalizeETag(etag));
            if (etags.size() == partCount) {
                cipher = null;
            }
            busy = false;
        }

        private synchronized void beginComplete(List<Part> parts) {
            requireIdle();
            if (etags.size() != partCount || parts.size() != partCount) {
                throw new IllegalStateException("GCM multipart upload requires all parts including the final tag");
            }
            for (int i = 0; i < parts.size(); i++) {
                Part part = parts.get(i);
                if (part == null || !Objects.equals(part.partNumber(), i + 1L)
                        || !etags.get(i).equals(normalizeETag(part.eTag()))) {
                    throw new IllegalArgumentException("GCM multipart completion list does not match successful uploads");
                }
            }
            busy = true;
        }

        private synchronized void beginAbort() {
            if (busy) {
                throw new IllegalStateException("GCM multipart operation is already in progress");
            }
            busy = true;
        }

        private synchronized void invalidate() {
            invalid = true;
            busy = false;
            cipher = null;
            etags.clear();
        }

        private void requireIdle() {
            if (invalid || busy) {
                throw new IllegalStateException("GCM multipart upload has failed or another operation is in progress");
            }
        }

        private static String normalizeETag(String value) {
            if (value != null && value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                return value.substring(1, value.length() - 1);
            }
            return value;
        }
    }

    /**
     * Validates the CSE context for uploadPart operations.
     */
    private static void validateCSEContext(InitiateMultipartUploadResult.CSEContext ctx) {
        if (ctx == null) {
            throw new IllegalArgumentException("CSEContext must not be null");
        }
        if (ctx.partSize() <= 0 || ctx.partSize() % CryptoScheme.BLOCK_SIZE != 0) {
            throw new IllegalArgumentException(
                    "CSEContext.partSize must be a positive multiple of "
                            + CryptoScheme.BLOCK_SIZE + " bytes, got: " + ctx.partSize());
        }
        if (!(ctx.contentCipher() instanceof ContentCipher)) {
            throw new IllegalArgumentException("CSEContext.contentCipher must be a ContentCipher instance");
        }
    }

    /**
     * Build crypto metadata map. Keys are WITHOUT x-oss-meta- prefix (the metadata() builder adds it).
     */
    private Map<String, String> buildCryptoHeaders(CipherData cipherData,
                                                   Long plainContentLen,
                                                   Long partSize, Long dataSize) {
        Map<String, String> meta = new LinkedHashMap<>();

        meta.put(CryptoHeaders.CRYPTO_KEY, Base64Utils.encodeToString(cipherData.encryptedKey()));
        byte[] encryptedIV = cipherData.encryptedIV();
        if (encryptedIV != null) {
            meta.put(CryptoHeaders.CRYPTO_IV, Base64Utils.encodeToString(encryptedIV));
        }

        CipherMetadata cm = cipherBuilder.getCipherMetadata();
        meta.put(CryptoHeaders.CRYPTO_CEK_ALG, cm.cekAlgorithm());
        meta.put(CryptoHeaders.CRYPTO_WRAP_ALG, cm.wrapAlgorithm());

        String matDesc = cm.matDesc();
        if (matDesc != null) {
            meta.put(CryptoHeaders.CRYPTO_MATDESC, matDesc);
        }

        if (plainContentLen != null && plainContentLen >= 0) {
            meta.put(CryptoHeaders.CRYPTO_UNENCRYPTION_CONTENT_LENGTH, String.valueOf(plainContentLen));
        }

        if (partSize != null) {
            meta.put(CryptoHeaders.CRYPTO_PART_SIZE, partSize.toString());
        }
        if (dataSize != null && dataSize > 0) {
            meta.put(CryptoHeaders.CRYPTO_DATA_SIZE, dataSize.toString());
        }

        return meta;
    }
}
