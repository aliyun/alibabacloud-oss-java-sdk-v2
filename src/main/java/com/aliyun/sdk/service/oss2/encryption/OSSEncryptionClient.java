package com.aliyun.sdk.service.oss2.encryption;

import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OperationOptions;
import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoScheme;
import com.aliyun.sdk.service.oss2.encryption.crypto.GcmCryptoScheme;
import com.aliyun.sdk.service.oss2.encryption.internal.AesCtrContentCipherBuilder;
import com.aliyun.sdk.service.oss2.encryption.internal.CipherBinaryData;
import com.aliyun.sdk.service.oss2.encryption.internal.CryptoHeaders;
import com.aliyun.sdk.service.oss2.encryption.internal.CryptoUtils;
import com.aliyun.sdk.service.oss2.encryption.internal.GcmContentCipher;
import com.aliyun.sdk.service.oss2.encryption.internal.GcmContentCipherBuilder;
import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoCipher;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.operations.ObjectBasic;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import com.aliyun.sdk.service.oss2.utils.Base64Utils;
import com.aliyun.sdk.service.oss2.utils.IOUtils;
import com.aliyun.sdk.service.oss2.utils.MapUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * OSS client wrapper that transparently encrypts uploads and decrypts downloads.
 * AES-256-CTR supports range reads and multipart uploads. AES-256-GCM supports authenticated downloads
 * of entire objects and sequential multipart uploads.
 * <p>
 * For multipart uploads, pass the encryption context returned by {@link #initiateMultipartUpload}
 * to {@link #uploadPart}. Use the same client instance for the entire GCM multipart upload.
 * <p>
 * For operations not directly supported, use {@link #unwrap()} to access the inner OSSClient.
 */
public final class OSSEncryptionClient implements AutoCloseable {

    private final OSSClient innerClient;
    private final ContentCipherBuilder cipherBuilder;
    private final boolean gcm;
    private final boolean gcmCommitment;
    private final long bufferSize;
    private final boolean delayedAuthentication;
    private final Map<String, GcmUpload> gcmUploads = new java.util.concurrent.ConcurrentHashMap<>();
    private final OSSAsyncClient asyncClient;
    private final ExecutorService cryptoExecutor;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public OSSEncryptionClient(OSSClient innerClient, EncryptionConfiguration encryptionConfig) {
        this(Objects.requireNonNull(innerClient, "innerClient"), null, encryptionConfig);
    }

    /** Creates an encryption client backed by asynchronous OSS operations. Only AES-GCM is supported. */
    public static OSSEncryptionClient forAsync(OSSAsyncClient client, EncryptionConfiguration configuration) {
        Objects.requireNonNull(configuration, "configuration");
        if (!configuration.algorithm().isGcm()) {
            throw new UnsupportedOperationException("Asynchronous encryption requires AES-GCM");
        }
        return new OSSEncryptionClient(null, Objects.requireNonNull(client, "client"), configuration);
    }

    private OSSEncryptionClient(OSSClient innerClient, OSSAsyncClient asyncClient,
                                EncryptionConfiguration encryptionConfig) {
        this.innerClient = innerClient;
        this.asyncClient = asyncClient;
        Objects.requireNonNull(encryptionConfig, "encryptionConfig");
        CryptoConfiguration cryptoConfig = encryptionConfig.cryptoConfig() != null
                ? encryptionConfig.cryptoConfig()
                : CryptoConfiguration.DEFAULT;
        this.gcm = encryptionConfig.algorithm().isGcm();
        this.gcmCommitment = encryptionConfig.algorithm() == ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT;
        this.bufferSize = encryptionConfig.bufferSize();
        this.delayedAuthentication = gcm && encryptionConfig.delayedAuthenticationMode();
        this.cipherBuilder = gcm
                ? new GcmContentCipherBuilder(encryptionConfig.masterCipher(), cryptoConfig, gcmCommitment)
                : new AesCtrContentCipherBuilder(encryptionConfig.masterCipher(), cryptoConfig);
        this.cryptoExecutor = asyncClient == null ? null : Executors.newFixedThreadPool(4, task -> {
            Thread thread = new Thread(task, "oss-async-encryption");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Returns the underlying synchronous client for operations that bypass encryption. */
    public OSSClient unwrap() {
        if (innerClient == null) {
            throw new UnsupportedOperationException("Use the asynchronous encryption methods or unwrapAsync()");
        }
        return innerClient;
    }

    /** Returns the underlying asynchronous client for operations that bypass encryption. */
    public OSSAsyncClient unwrapAsync() {
        if (asyncClient == null) {
            throw new UnsupportedOperationException("Create the encryption client with forAsync()");
        }
        return asyncClient;
    }

    @Override
    public void close() throws Exception {
        List<CompletableFuture<?>> inFlight;
        synchronized (gcmUploads) {
            closed = true;
            gcmUploads.values().forEach(GcmUpload::invalidate);
            gcmUploads.clear();
            inFlight = new ArrayList<>(pending);
        }
        if (asyncClient == null) {
            innerClient.close();
        } else {
            inFlight.forEach(future -> future.cancel(true));
            cryptoExecutor.shutdownNow();
            asyncClient.close();
        }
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
        if (headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_TAG)
                || headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT)
                || (algorithm != null && !CryptoScheme.AES_CTR.getContentCipherAlgorithm().equals(algorithm))) {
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

    /** Uploads an AES-GCM object using the underlying asynchronous client. */
    public CompletableFuture<PutObjectResult> putObjectAsync(PutObjectRequest request) {
        return putObjectAsync(request, OperationOptions.defaults());
    }

    public CompletableFuture<PutObjectResult> putObjectAsync(PutObjectRequest request, OperationOptions options) {
        return startAsync(result -> {
            GcmBody<PutObjectRequest> body = prepareGcmPut(request);
            sendGcmBody(result, body.stream, () -> asyncClient.putObjectAsync(body.request, singleAttempt(options)),
                    value -> {}, () -> {});
        });
    }

    /** Downloads an AES-GCM object. Close the result and read to EOF in delayed authentication mode. */
    public CompletableFuture<GetObjectResult> getObjectAsync(GetObjectRequest request) {
        return getObjectAsync(request, OperationOptions.defaults());
    }

    public CompletableFuture<GetObjectResult> getObjectAsync(GetObjectRequest request, OperationOptions options) {
        return startAsync(result -> {
            validateGcmGet(request);
            CompletableFuture<Void> cancel = new CompletableFuture<>();
            onCancel(result, () -> cancel.complete(null));
            if (result.isDone()) {
                return;
            }
            ObjectBasic.getObjectStreamAsync(asyncClient, request, singleAttempt(options), cancel)
                    .whenComplete((raw, failure) -> {
                        if (failure != null) {
                            result.completeExceptionally(failure);
                            return;
                        }
                        onCancel(result, () -> closeQuietly(raw));
                        try {
                            cryptoExecutor.execute(() -> {
                                if (result.isDone()) {
                                    return;
                                }
                                try {
                                    GetObjectResult decrypted = decryptGcmObject(raw);
                                    if (!result.complete(decrypted)) {
                                        closeQuietly(decrypted);
                                    }
                                } catch (Throwable error) {
                                    result.completeExceptionally(error);
                                }
                            });
                        } catch (RejectedExecutionException error) {
                            closeQuietly(raw);
                            result.completeExceptionally(error);
                        }
                    });
        });
    }

    /** Starts a sequential AES-GCM multipart upload on this client. */
    public CompletableFuture<InitiateMultipartUploadResult> initiateMultipartUploadAsync(InitiateMultipartUploadRequest request) {
        return initiateMultipartUploadAsync(request, OperationOptions.defaults());
    }

    public CompletableFuture<InitiateMultipartUploadResult> initiateMultipartUploadAsync(
            InitiateMultipartUploadRequest request, OperationOptions options) {
        return startAsync(result -> {
            GcmInitiate prepared = prepareGcmInitiate(request);
            if (result.isDone()) {
                prepared.upload.invalidate();
                return;
            }
            asyncClient.initiateMultipartUploadAsync(prepared.request, singleAttempt(options))
                    .whenComplete((raw, failure) -> {
                        if (failure != null) {
                            prepared.upload.invalidate();
                            result.completeExceptionally(failure);
                            return;
                        }
                        try {
                            if (result.isDone() || !result.complete(registerGcmUpload(raw, prepared.upload))) {
                                discardAsyncInitiate(raw, prepared.upload);
                            }
                        } catch (Throwable error) {
                            if (result.isCancelled()) {
                                discardAsyncInitiate(raw, prepared.upload);
                            }
                            result.completeExceptionally(error);
                        }
                    });
        });
    }

    /** Uploads the next part. Wait for a successful result before submitting the following part. */
    public CompletableFuture<UploadPartResult> uploadPartAsync(InitiateMultipartUploadResult.CSEContext context,
                                                             UploadPartRequest request) {
        return uploadPartAsync(context, request, OperationOptions.defaults());
    }

    public CompletableFuture<UploadPartResult> uploadPartAsync(InitiateMultipartUploadResult.CSEContext context,
                                                             UploadPartRequest request, OperationOptions options) {
        return startAsync(result -> {
            GcmUpload upload = validateGcmPart(context, request);
            long length = gcmInputLength(request.body(), request.headers());
            CryptoCipher cipher = upload.beginPart(request.partNumber(), length);
            try {
                GcmBody<UploadPartRequest> body = prepareGcmPart(request, upload, cipher, length);
                sendGcmBody(result, body.stream, () -> asyncClient.uploadPartAsync(body.request, singleAttempt(options)),
                        value -> upload.finishPart(value.eTag()), upload::invalidate);
            } catch (Throwable error) {
                upload.invalidate();
                throw error;
            }
        });
    }

    /** Completes an AES-GCM multipart upload using the successful part receipts. */
    public CompletableFuture<CompleteMultipartUploadResult> completeMultipartUploadAsync(CompleteMultipartUploadRequest request) {
        return completeMultipartUploadAsync(request, OperationOptions.defaults());
    }

    public CompletableFuture<CompleteMultipartUploadResult> completeMultipartUploadAsync(
            CompleteMultipartUploadRequest request, OperationOptions options) {
        return startAsync(result -> {
            validateGcmComplete(request);
            GcmUpload upload = findGcmUpload(request.uploadId(), request.bucket(), request.key());
            CompleteMultipartUploadRequest checked = prepareGcmComplete(request, upload);
            sendTerminal(result, () -> asyncClient.completeMultipartUploadAsync(checked, singleAttempt(options)),
                    () -> removeGcmUpload(request.uploadId(), upload));
        });
    }

    /** Aborts an upload and discards any local encryption state. */
    public CompletableFuture<AbortMultipartUploadResult> abortMultipartUploadAsync(AbortMultipartUploadRequest request) {
        return abortMultipartUploadAsync(request, OperationOptions.defaults());
    }

    public CompletableFuture<AbortMultipartUploadResult> abortMultipartUploadAsync(
            AbortMultipartUploadRequest request, OperationOptions options) {
        return startAsync(result -> {
            GcmUpload upload = request.uploadId() == null ? null : gcmUploads.get(request.uploadId());
            if (upload != null) {
                upload.requireObject(request.bucket(), request.key());
                upload.beginAbort();
            }
            sendTerminal(result, () -> asyncClient.abortMultipartUploadAsync(request, options),
                    () -> removeGcmUpload(request.uploadId(), upload));
        });
    }

    private <T> CompletableFuture<T> startAsync(Consumer<CompletableFuture<T>> start) {
        unwrapAsync();
        CompletableFuture<T> result = new CompletableFuture<>();
        synchronized (gcmUploads) {
            if (closed) {
                result.completeExceptionally(new IllegalStateException("Encryption client is closed"));
                return result;
            }
            pending.add(result);
        }
        result.whenComplete((value, error) -> pending.remove(result));
        try {
            cryptoExecutor.execute(() -> {
                if (!result.isDone()) {
                    try {
                        start.accept(result);
                    } catch (Throwable failure) {
                        result.completeExceptionally(failure);
                    }
                }
            });
        } catch (RejectedExecutionException failure) {
            result.completeExceptionally(failure);
        }
        return result;
    }

    private static void onCancel(CompletableFuture<?> result, Runnable cleanup) {
        result.whenComplete((value, error) -> {
            if (result.isCancelled()) {
                cleanup.run();
            }
        });
    }

    private static <T> void sendGcmBody(CompletableFuture<T> result, GcmContentCipher.UploadStream stream,
                                       Supplier<CompletableFuture<T>> send, Consumer<T> confirm, Runnable invalidate) {
        onCancel(result, () -> {
            invalidate.run();
            closeQuietly(stream);
        });
        if (result.isDone()) {
            return;
        }
        try {
            CompletableFuture<T> request = send.get();
            onCancel(result, () -> request.cancel(true));
            request.whenComplete((value, error) -> {
                Throwable failure = error;
                try (GcmContentCipher.UploadStream body = stream) {
                    if (failure == null && !result.isDone()) {
                        body.requireFullyConsumed();
                    }
                } catch (Throwable closeFailure) {
                    if (failure == null) {
                        failure = closeFailure;
                    } else if (failure != closeFailure) {
                        failure.addSuppressed(closeFailure);
                    }
                }
                if (failure == null && !result.isDone()) {
                    try {
                        confirm.accept(value);
                        if (result.complete(value)) {
                            return;
                        }
                    } catch (Throwable confirmationFailure) {
                        failure = confirmationFailure;
                    }
                }
                invalidate.run();
                if (failure != null) {
                    result.completeExceptionally(failure);
                }
            });
        } catch (Throwable failure) {
            invalidate.run();
            closeQuietly(stream);
            result.completeExceptionally(failure);
        }
    }

    private static <T> void sendTerminal(CompletableFuture<T> result, Supplier<CompletableFuture<T>> send, Runnable cleanup) {
        onCancel(result, cleanup);
        if (result.isDone()) {
            return;
        }
        try {
            send.get().whenComplete((value, failure) -> {
                cleanup.run();
                if (failure == null) {
                    result.complete(value);
                } else {
                    result.completeExceptionally(failure);
                }
            });
        } catch (Throwable failure) {
            cleanup.run();
            result.completeExceptionally(failure);
        }
    }

    private void discardAsyncInitiate(InitiateMultipartUploadResult result, GcmUpload upload) {
        String uploadId = gcmUploadId(result);
        removeGcmUpload(uploadId, upload);
        if (uploadId != null && !uploadId.isEmpty() && !closed) {
            try {
                asyncClient.abortMultipartUploadAsync(AbortMultipartUploadRequest.newBuilder()
                        .bucket(upload.bucket).key(upload.key).uploadId(uploadId).build());
            } catch (RuntimeException ignored) {
                // Best effort: the server session may need to be cleaned up by the caller's lifecycle rules.
            }
        }
    }

    private static void closeQuietly(AutoCloseable resource) {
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
        if (length < 0 || length > (1L << 36) - 32) {
            throw new IllegalArgumentException("Invalid plaintext length for AES-GCM upload");
        }
    }

    private GetObjectResult getGcmObject(GetObjectRequest request, OperationOptions options) {
        validateGcmGet(request);
        return decryptGcmObject(unwrap().getObject(request, options));
    }

    private static void validateGcmGet(GetObjectRequest request) {
        if (request.headers().keySet().stream().anyMatch("Range"::equalsIgnoreCase)
                || request.parameters().containsKey("partNumber") || request.process() != null
                || request.dataConsumerSupplier() != null) {
            throw new UnsupportedOperationException("GCM GetObject requires a full, unprocessed object");
        }
    }

    private GetObjectResult decryptGcmObject(GetObjectResult result) {
        InputStream stream = result.body();
        try (InputStream bufferedBody = delayedAuthentication ? null : stream) {
            Map<String, String> headers = result.headers();
            if (result.statusCode() == 206 || result.contentRange() != null) {
                throw new UnsupportedOperationException("GCM GetObject does not support partial responses");
            }
            Envelope envelope = Envelope.fromHeaders(headers);
            String format = envelope.format();
            boolean committed = CryptoHeaders.GCM_COMMIT_V1.equals(format);
            boolean tail = committed || CryptoHeaders.GCM_TAIL_V1.equals(format);
            if (!tail && (format != null || headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT))) {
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
            if (!committed && (envelope.messageId() != null || envelope.keyCommitment() != null)) {
                throw new IllegalArgumentException("Unexpected GCM key commitment metadata for a non-committing envelope");
            }
            byte[] detachedTag = null;
            if (tail) {
                if (headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_TAG)) {
                    throw new IllegalArgumentException("Conflicting GCM authentication tag metadata");
                }
            } else {
                if (headers.containsKey(CryptoHeaders.X_OSS_META_CRYPTO_PART_SIZE)) {
                    throw new IllegalArgumentException("Legacy GCM format does not support multipart envelopes");
                }
                detachedTag = Base64Utils.decodeString(envelope.authenticationTag());
                if (detachedTag == null || detachedTag.length != GcmCryptoScheme.GCM_TAG_LENGTH) {
                    throw new IllegalArgumentException("GCM requires a 16-byte authentication tag in the envelope");
                }
            }
            int tagInBody = tail ? GcmCryptoScheme.GCM_TAG_LENGTH : 0;
            Long wireLength = contentLength(headers);
            if (wireLength == null) {
                throw new IllegalArgumentException((delayedAuthentication ? "Streaming" : "Buffered")
                        + " GCM GetObject requires Content-Length");
            }
            if (!delayedAuthentication && wireLength > bufferSize) {
                int mib = 1024 * 1024;
                String size = bufferSize % mib == 0 ? (bufferSize / mib) + " MiB" : bufferSize + " bytes";
                throw new UnsupportedOperationException("GCM GetObject exceeds the configured buffer size of "
                        + size + "; use setBufferSize to change it");
            }
            if (wireLength < tagInBody) {
                throw new IllegalArgumentException("GCM response body is too short");
            }
            long plaintextLength = wireLength - tagInBody;
            if (stream == null) {
                throw new IllegalStateException("Missing GCM response body");
            }
            if (plaintextLength > (1L << 36) - 32) {
                throw new IllegalArgumentException("Invalid GCM response length");
            }
            int detachedTagLength = detachedTag == null ? 0 : detachedTag.length;
            if (!delayedAuthentication && wireLength > Integer.MAX_VALUE - 8L - detachedTagLength) {
                throw new UnsupportedOperationException("GCM GetObject exceeds the Java array capacity for buffered decryption");
            }
            GcmContentCipher cipher = null;
            if (committed || delayedAuthentication) {
                validateGcmPlaintextLength(envelope, plaintextLength);
                cipher = (GcmContentCipher) cipherBuilder.fromEnvelope(envelope);
            }
            if (delayedAuthentication) {
                return withGcmBody(result, plaintextLength, cipher.openDelayedDownload(stream, wireLength, detachedTag));
            }
            byte[] ciphertext = readGcmBody(bufferedBody, wireLength.intValue());
            if (cipher == null) {
                validateGcmPlaintextLength(envelope, plaintextLength);
                cipher = (GcmContentCipher) cipherBuilder.fromEnvelope(envelope);
            }
            byte[] input = ciphertext;
            if (detachedTag != null) {
                input = Arrays.copyOf(ciphertext, ciphertext.length + detachedTag.length);
                System.arraycopy(detachedTag, 0, input, ciphertext.length, detachedTag.length);
            }
            // Verify the tag before returning any plaintext to the caller.
            byte[] plaintext = cipher.decryptBytes(input);
            if (plaintext.length != plaintextLength) {
                throw new IllegalStateException("Unexpected GCM plaintext length");
            }
            return withGcmBody(result, plaintextLength, new ByteArrayInputStream(plaintext));
        } catch (RuntimeException | Error failure) {
            try (InputStream abandoned = delayedAuthentication ? stream : null) {
                throw failure;
            } catch (IOException closeFailure) {
                throw new UncheckedIOException(closeFailure);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the GCM download body", e);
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
