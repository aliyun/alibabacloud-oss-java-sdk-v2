package com.aliyun.sdk.service.oss2.encryption;

import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import com.aliyun.sdk.service.oss2.OperationOptions;
import com.aliyun.sdk.service.oss2.credentials.StaticCredentialsProvider;
import com.aliyun.sdk.service.oss2.encryption.internal.CryptoHeaders;
import com.aliyun.sdk.service.oss2.exceptions.InconsistentException;
import com.aliyun.sdk.service.oss2.hash.CRC64;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import com.aliyun.sdk.service.oss2.transport.HttpClient;
import com.aliyun.sdk.service.oss2.transport.RequestContext;
import com.aliyun.sdk.service.oss2.transport.RequestMessage;
import com.aliyun.sdk.service.oss2.transport.ResponseMessage;
import com.aliyun.sdk.service.oss2.utils.MapUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.HKDFParameters;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.MGF1ParameterSpec;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class OSSEncryptionClientTest {

    private static final String PRIVATE_KEY_PEM_PKCS1 =
            "-----BEGIN RSA PRIVATE KEY-----\n"
                    + "MIICWwIBAAKBgQC4PMUWCK9kNTa8fHuZgc1aXfczrO1D6tyOkyhjdxa7LnRE5nXU\n"
                    + "RTjla3YWbjqgPXHOKbcd6SSY0RWq8mZ5zLyqvUJP9QsuY5k5Ic1sumHCJDIYfxu5\n"
                    + "qnHx28Zm6I/QWnNzXRioiK9+KfyOcKoHnkEbezu93XPCYYXuBzuuPHTC/wIDAQAB\n"
                    + "AoGAHrqsGL+8GVey2H9e0jzPNppjp+/Y5zIeNX2gB+8OEIxwAin6Tzx4f/OLj7Q0\n"
                    + "/RMij0Nv8oI3g3GkTo39v6UBdqSFK2MgeUz7Ly1mUOBWOhgVyoV3+QO6E9kKK7Pc\n"
                    + "7j3iSFM4cdqYxWLOteD4/mwi4PSZVmheaKkRPpzzXRKpMyECQQDbe5E59sYPRurR\n"
                    + "88kO0wAAro5jkSqVJq5qFFANwYb0APAOQPMqdO2IeJJS+YFzu664WhOd7Chri18q\n"
                    + "q8cWRVRRAkEA1uP/kqMj4vWJespLAvURkiCfyb+R1I9asnNUqIhOcJNjogLYfx5k\n"
                    + "PLcYBCRHMAqKNkNfH/beDdJ4m7y0QfpeTwJAG1Z50VF2fAKmTv5hhbIsZulXHPnA\n"
                    + "5xEJWncrPXtkdtIDFJNsdlZYG86A00r2n9a5vYaiuOHoavTSJrt8sb5y8QJAbvtL\n"
                    + "yDjXVOUIvtDxUrKtA3Iz9CcrMsNizR0BURUspbmJUGf11hklHbJWBfWSin43CXVc\n"
                    + "EI8X+b2EqrIXyqd6wwJAeN8UplEZ+lHBuS205xVuNDGLMvUuyfS0ZP/9XI7KXXZ4\n"
                    + "pqVQ0fDp/3CIMeYxEzfJpx2EHLkSSLfowYQXOJESaw==\n"
                    + "-----END RSA PRIVATE KEY-----";

    private static final String PUBLIC_KEY_PEM_X509 =
            "-----BEGIN PUBLIC KEY-----\n"
                    + "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQC4PMUWCK9kNTa8fHuZgc1aXfcz\n"
                    + "rO1D6tyOkyhjdxa7LnRE5nXURTjla3YWbjqgPXHOKbcd6SSY0RWq8mZ5zLyqvUJP\n"
                    + "9QsuY5k5Ic1sumHCJDIYfxu5qnHx28Zm6I/QWnNzXRioiK9+KfyOcKoHnkEbezu9\n"
                    + "3XPCYYXuBzuuPHTC/wIDAQAB\n"
                    + "-----END PUBLIC KEY-----";

    private StubOSSClient stubClient;
    private OSSEncryptionClient encClient;

    @BeforeEach
    void setUp() {
        RSAPublicKey pub = RsaMasterCipher.parsePublicKeyFromPem(PUBLIC_KEY_PEM_X509);
        RSAPrivateKey priv = RsaMasterCipher.parsePrivateKeyFromPemPKCS1(PRIVATE_KEY_PEM_PKCS1);
        MasterCipher masterCipher = RsaMasterCipher.of(new KeyPair(pub, priv), null);

        EncryptionConfiguration encConfig = EncryptionConfiguration.newBuilder()
                .masterCipher(masterCipher)
                .build();

        stubClient = new StubOSSClient();
        encClient = new OSSEncryptionClient(stubClient, encConfig);
    }

    @Test
    void gcmStoresTailTagAndReturnsOnlyVerifiedPlaintext() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        byte[] input = new byte[4097];
        new Random(37).nextBytes(input);
        gcm.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .metadata(Collections.singletonMap("owner", "application"))
                .contentLength(input.length).body(BinaryData.fromStream(new ByteArrayInputStream(input))).build());
        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        assertThat(stored.headers).containsEntry(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG, "AES/GCM/NoPadding,gcm-tail-v1")
                .containsEntry(CryptoHeaders.X_OSS_META_CRYPTO_UNENCRYPTION_CONTENT_LENGTH, "4097")
                .containsEntry("Content-Length", "4113").containsEntry("x-oss-meta-owner", "application")
                .doesNotContainKeys(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT, CryptoHeaders.X_OSS_META_CRYPTO_TAG);
        assertThat(stored.body).hasSize(input.length + 16);
        assertThat(Arrays.copyOf(stored.body, input.length)).isNotEqualTo(input);
        GetObjectResult result = gcm.getObject(gcmGetRequest());
        assertThat(result.contentLength()).isEqualTo((long) input.length);
        assertThat(readBytes(result.body())).isEqualTo(input);

        assertThatThrownBy(() -> encClient.getObject(gcmGetRequest()))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("AES-CTR");
    }

    @Test
    void committingGcmUsesIndependentHkdfOutputsAndAuthenticatesTheBody() throws Exception {
        MasterCipher master = testRsaMasterCipher();
        byte[] plaintext = "binary data".getBytes(StandardCharsets.UTF_8);
        try (OSSEncryptionClient client = gcmClient(master, ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT)) {
            putGcmTestObject(client);
            StubOSSClient.StoredObject first = stubClient.getStored("b", "gcm");
            assertThat(first.headers).containsEntry(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG,
                            "AES-256-GCM-HKDF-SHA512-COMMIT-KEY,gcm-commit-v1")
                    .doesNotContainKeys(CryptoHeaders.X_OSS_META_CRYPTO_IV, CryptoHeaders.X_OSS_META_CRYPTO_FORMAT,
                            CryptoHeaders.X_OSS_META_CRYPTO_TAG);
            byte[] messageId = Base64.getDecoder().decode(first.headers.get(CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID));
            byte[] commitment = Base64.getDecoder().decode(first.headers.get(CryptoHeaders.X_OSS_META_CRYPTO_KEY_COMMITMENT));
            byte[] dataKey = master.decrypt(Base64.getDecoder().decode(first.headers.get(CryptoHeaders.X_OSS_META_CRYPTO_KEY)));
            assertThat(messageId).hasSize(28);
            assertThat(commitment).isEqualTo(referenceHkdf(dataKey, messageId, "COMMITKEY", 28));
            byte[] contentKey = referenceHkdf(dataKey, messageId, "DERIVEKEY", 32);
            byte[] iv = new byte[12];
            Arrays.fill(iv, (byte) 1);
            Cipher reference = Cipher.getInstance("AES/GCM/NoPadding");
            reference.init(Cipher.DECRYPT_MODE, new SecretKeySpec(contentKey, "AES"), new GCMParameterSpec(128, iv));
            reference.updateAAD("OSS/gcm-commit-v1".getBytes(StandardCharsets.US_ASCII));
            assertThat(reference.doFinal(first.body)).isEqualTo(plaintext);

            putGcmTestObject(client);
            StubOSSClient.StoredObject second = stubClient.getStored("b", "gcm");
            assertThat(second.headers.get(CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID))
                    .isNotEqualTo(first.headers.get(CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID));
            assertThat(master.decrypt(Base64.getDecoder().decode(second.headers.get(CryptoHeaders.X_OSS_META_CRYPTO_KEY))))
                    .isNotEqualTo(dataKey);
            try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                assertThat(readBytes(result.body())).isEqualTo(plaintext);
            }
            second.body[second.body.length - 1] ^= 1;
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("GCM authentication failed");
        }
    }

    private static byte[] referenceHkdf(byte[] dataKey, byte[] messageId, String label, int size) {
        HKDFBytesGenerator hkdf = new HKDFBytesGenerator(new SHA512Digest());
        hkdf.init(new HKDFParameters(dataKey, messageId,
                ("OSS/gcm-commit-v1/" + label).getBytes(StandardCharsets.US_ASCII)));
        byte[] output = new byte[size];
        hkdf.generateBytes(output, 0, size);
        return output;
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void committingGcmRejectsWrongKeyAndInvalidEnvelopeBeforeReading(boolean delayed) throws Exception {
        AtomicInteger closed = new AtomicInteger();
        stubClient = new StubOSSClient() {
            @Override
            public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
                GetObjectResult raw = super.getObject(request, options);
                return raw.toBuilder().innerBody(new InputStream() {
                    @Override
                    public int read() {
                        throw new AssertionError("Invalid key commitment must not read ciphertext");
                    }

                    @Override
                    public void close() throws IOException {
                        closed.incrementAndGet();
                        raw.body().close();
                    }
                }).build();
            }
        };
        MasterCipher master = testRsaMasterCipher();
        try (OSSEncryptionClient client = new OSSEncryptionClient(stubClient, EncryptionConfiguration.newBuilder()
                .masterCipher(master).algorithm(ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT)
                .enableDelayedAuthenticationMode(delayed).build());
             OSSEncryptionClient legacy = gcmClient(master);
             OSSEncryptionClient ctr = new OSSEncryptionClient(stubClient,
                     EncryptionConfiguration.newBuilder().masterCipher(master).build())) {
            putGcmTestObject(client);
            client.putObject(PutObjectRequest.newBuilder().bucket("b").key("other").body(BinaryData.fromString("other")).build());
            Map<String, String> headers = stubClient.getStored("b", "gcm").headers;
            Map<String, String> other = stubClient.getStored("b", "other").headers;
            String key = CryptoHeaders.X_OSS_META_CRYPTO_KEY;
            String originalKey = headers.put(key, other.get(key));
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment validation failed");
            headers.put(key, originalKey);
            String messageId = CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID;
            String originalId = headers.put(messageId, other.get(messageId));
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment validation failed");
            headers.put(messageId, originalId);
            String commitment = CryptoHeaders.X_OSS_META_CRYPTO_KEY_COMMITMENT;
            String originalCommitment = headers.put(commitment, other.get(commitment));
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment validation failed");
            headers.put(commitment, "?");
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment value");
            headers.remove(commitment);
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment value");
            headers.put(commitment, originalCommitment);
            assertThatThrownBy(() -> legacy.getObject(gcmGetRequest())).hasMessageContaining("requires AES-GCM with key commitment");
            assertThatThrownBy(() -> ctr.getObject(gcmGetRequest())).hasMessageContaining("AES-CTR");
            putGcmTestObject(legacy);
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment is required");
            assertThat(closed.get()).isEqualTo(8);
        }
    }

    @Test
    void gcmPutTransportCrcCoversTheTailTag() throws Exception {
        byte[] input = new byte[8193];
        new Random(43).nextBytes(input);
        AtomicInteger requests = new AtomicInteger();
        HttpClient http = new HttpClient() {
            @Override
            public ResponseMessage send(RequestMessage request, RequestContext context) {
                byte[] wire = readBytes(request.body().toStream());
                assertThat(wire).hasSize(input.length + 16);
                assertThat(request.headers()).containsEntry("Content-Length", Integer.toString(wire.length))
                        .containsEntry(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG, "AES/GCM/NoPadding,gcm-tail-v1")
                        .doesNotContainKeys(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT, CryptoHeaders.X_OSS_META_CRYPTO_TAG);
                if (requests.incrementAndGet() == 2) {
                    wire[wire.length - 1] ^= 1;
                }
                CRC64 crc = new CRC64(wire, wire.length);
                return ResponseMessage.newBuilder().statusCode(200).headers(Collections.singletonMap(
                        "x-oss-hash-crc64ecma", Long.toUnsignedString(crc.getValue()))).build();
            }
        };
        OSSClient inner = OSSClient.newBuilder().region("cn-hangzhou")
                .credentialsProvider(new StaticCredentialsProvider("ak", "sk")).httpClient(http).build();
        try (OSSEncryptionClient gcm = new OSSEncryptionClient(inner, EncryptionConfiguration.newBuilder()
                .masterCipher(testRsaMasterCipher()).algorithm(ContentEncryptionAlgorithm.AES_GCM).build())) {
            PutObjectRequest request = PutObjectRequest.newBuilder().bucket("test-bucket").key("gcm")
                    .body(BinaryData.fromBytes(input)).build();
            assertThat(gcm.putObject(request).statusCode()).isEqualTo(200);
            assertThatThrownBy(() -> gcm.putObject(request)).hasRootCauseInstanceOf(InconsistentException.class);
            assertThat(requests.get()).isEqualTo(2);
        }
    }

    @Test
    void gcmRejectsTamperedCiphertextAndTruncatedObjectBeforeReturningResult() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        putGcmTestObject(gcm);
        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        stored.body[0] ^= 1;
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("GCM authentication failed");
        stored.body[0] ^= 1;
        stored.body[stored.body.length - 1] ^= 1;
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("GCM authentication failed");
        stubClient.objects.put("b/gcm", new StubOSSClient.StoredObject(
                Arrays.copyOf(stored.body, stored.body.length - 1), stored.headers));
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("length");
    }

    @Test
    void gcmRejectsTamperedMissingAndMalformedTags() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        putGcmTestObject(gcm);
        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        Map<String, String> headers = stored.headers;
        String algorithm = CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG;
        String tagHeader = CryptoHeaders.X_OSS_META_CRYPTO_TAG;
        int size = stored.body.length - 16;
        byte[] tag = Arrays.copyOfRange(stored.body, size, stored.body.length);
        headers.put(tagHeader, Base64.getEncoder().encodeToString(tag));
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest())).hasMessageContaining("Conflicting GCM authentication tag");
        headers.put(algorithm, "AES/GCM/NoPadding,future-version");
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest())).hasMessageContaining("Unknown GCM");
        headers.put(algorithm, "AES/GCM/NoPadding");
        headers.put(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT, "future-version");
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest())).hasMessageContaining("Unknown GCM");
        headers.remove(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT);
        stubClient.objects.put("b/gcm", new StubOSSClient.StoredObject(Arrays.copyOf(stored.body, size), headers));
        assertThat(readStream(gcm.getObject(gcmGetRequest()).body())).isEqualTo("binary data");
        tag[0] ^= 1;
        headers.put(tagHeader, Base64.getEncoder().encodeToString(tag));
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("GCM authentication failed");
        for (String invalid : Arrays.asList("?", "AA==", null)) {
            if (invalid == null) {
                headers.remove(tagHeader);
            } else {
                headers.put(tagHeader, invalid);
            }
            assertThatThrownBy(() -> gcm.getObject(gcmGetRequest())).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void gcmRejectsAmbiguousAndMalformedAlgorithmFormats() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        putGcmTestObject(gcm);
        Map<String, String> headers = stubClient.getStored("b", "gcm").headers;
        String algorithm = CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG;
        String format = CryptoHeaders.X_OSS_META_CRYPTO_FORMAT;
        headers.put(format, CryptoHeaders.GCM_TAIL_V1);
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Conflicting GCM envelope format");
        headers.remove(format);
        for (String malformed : Arrays.asList(",gcm-tail-v1", "AES/GCM/NoPadding,", "AES/GCM/NoPadding,gcm-tail-v1,extra")) {
            headers.put(algorithm, malformed);
            assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Invalid GCM algorithm and format");
        }
        headers.put(algorithm, "AES/CTR/NoPadding,gcm-tail-v1");
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest())).hasMessageContaining("does not match AES-GCM");
    }

    @Test
    void gcmDoesNotDowngradeForCtrOrMissingEnvelope() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        putGcmTestObject(encClient);
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("AES-GCM");
        stubClient.getStored("b", "gcm").headers.clear();
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("Encrypted CEK or IV");
    }

    @Test
    void gcmRejectsUnsupportedOperationsBeforeDelegating() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest().toBuilder().range("bytes=0-1").build()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest().toBuilder().process("image/info").build()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest().toBuilder().parameter("partNumber", "1").build()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> gcm.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .body(BinaryData.fromStream(new ByteArrayInputStream(new byte[0]))).build()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("known Content-Length");
        assertThatThrownBy(() -> gcm.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .body(BinaryData.fromStream(new ByteArrayInputStream(new byte[0]), (long) Integer.MAX_VALUE)).build()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("multipart");
        assertThatThrownBy(() -> gcm.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .contentMd5("md5").body(BinaryData.fromString("binary")).build()))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("Content-MD5");
        assertThat(stubClient.getStored("b", "gcm")).isNull();
    }

    @Test
    void gcmSupportsEmptyObjects() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        gcm.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .body(BinaryData.fromBytes(new byte[0])).build());
        assertThat(stubClient.getStored("b", "gcm").body).hasSize(16);
        assertThat(readBytes(gcm.getObject(gcmGetRequest()).body())).isEmpty();
    }

    @Test
    void gcmWithLocalAndRemoteOaepSha256UsesKmsCompatibleParameters() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        AtomicInteger unwrapCalls = new AtomicInteger();
        MasterCipher remote = OaepRsaMasterCipher.ofSha256WithRemoteDecryptor((RSAPublicKey) keyPair.getPublic(), null,
                wrapped -> {
                    try {
                        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
                        cipher.init(Cipher.DECRYPT_MODE, keyPair.getPrivate(), new OAEPParameterSpec(
                                "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
                        unwrapCalls.incrementAndGet();
                        return cipher.doFinal(wrapped);
                    } catch (GeneralSecurityException e) {
                        throw new IllegalStateException(e);
                    }
                });
        OSSEncryptionClient gcm = gcmClient(remote);
        putGcmTestObject(gcm);
        assertThat(stubClient.getStored("b", "gcm").headers).containsEntry(CryptoHeaders.X_OSS_META_CRYPTO_WRAP_ALG,
                OaepRsaMasterCipher.WRAP_ALGORITHM_SHA256);
        assertThat(readStream(gcm.getObject(gcmGetRequest()).body())).isEqualTo("binary data");
        assertThat(unwrapCalls.get()).isEqualTo(2);
        OSSEncryptionClient local = gcmClient(OaepRsaMasterCipher.ofSha256(keyPair, null));
        assertThat(readStream(local.getObject(gcmGetRequest()).body())).isEqualTo("binary data");
    }

    @Test
    void gcmPutRejectsShortAndLongStreamsWithoutA64MiBUploadLimit() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        for (long declared : new long[]{1, 3, 64L * 1024 * 1024 + 1}) {
            assertThatThrownBy(() -> gcm.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                    .body(BinaryData.fromStream(new ByteArrayInputStream(new byte[2]), declared)).build()))
                    .hasRootCauseInstanceOf(IOException.class);
        }
        assertThat(stubClient.getStored("b", "gcm")).isNull();
        assertThatThrownBy(() -> gcm.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .metadata(Collections.singletonMap(CryptoHeaders.CRYPTO_FORMAT, "other"))
                .body(BinaryData.fromString("x")).build())).hasMessageContaining("reserved");
    }

    @Test
    void gcmPutRejectsMismatchedLengthsAndDisablesReadsAfterFailure() {
        stubClient = new StubOSSClient() {
            @Override
            public PutObjectResult putObject(PutObjectRequest request, OperationOptions options) {
                InputStream encrypted = request.body().toStream();
                assertThatThrownBy(encrypted::read).isInstanceOf(IOException.class).hasMessageContaining("longer");
                assertThatThrownBy(encrypted::read).isInstanceOf(IOException.class).hasMessageContaining("cannot be replayed");
                return PutObjectResult.newBuilder().statusCode(200).build();
            }
        };
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        PutObjectRequest.Builder put = PutObjectRequest.newBuilder().bucket("b").key("gcm").contentLength(1);
        assertThatThrownBy(() -> gcm.putObject(put.body(BinaryData.fromBytes(new byte[2])).build()))
                .hasMessageContaining("does not match");
        assertThatThrownBy(() -> gcm.putObject(put.body(BinaryData.fromStream(new ByteArrayInputStream(new byte[2]))).build()))
                .hasMessageContaining("not fully consumed");
    }

    @Test
    void gcmUsesEncryptedContentLengthAtTheDefaultBufferBoundary() {
        int defaultSize = 64 * 1024 * 1024;
        AtomicInteger declaredLength = new AtomicInteger(defaultSize);
        AtomicInteger reads = new AtomicInteger();
        stubClient = new StubOSSClient() {
            @Override
            public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
                GetObjectResult result = super.getObject(request, options);
                Map<String, String> headers = MapUtils.caseInsensitiveMap();
                headers.putAll(result.headers());
                headers.put("Content-Length", Integer.toString(declaredLength.get()));
                return result.toBuilder().headers(headers).innerBody(new InputStream() {
                    @Override
                    public int read() {
                        reads.incrementAndGet();
                        return -1;
                    }
                }).build();
            }
        };
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        putGcmTestObject(gcm);
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("shorter than its declared Content-Length");
        assertThat(reads.get()).isPositive();

        reads.set(0);
        for (int length : new int[]{defaultSize + 1, defaultSize + 16}) {
            declaredLength.set(length);
            assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                    .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("64 MiB");
        }
        assertThat(reads.get()).isZero();

        declaredLength.set(Integer.MAX_VALUE);
        OSSEncryptionClient largeBuffer = gcmClient(testRsaMasterCipher(), 3L * 1024 * 1024 * 1024);
        assertThatThrownBy(() -> largeBuffer.getObject(gcmGetRequest()))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("Java array capacity");
        assertThat(reads.get()).isZero();
    }

    @Test
    void gcmBufferSizeValidatesAwsConfigurationBounds() {
        EncryptionConfiguration.Builder builder = EncryptionConfiguration.newBuilder()
                .masterCipher(testRsaMasterCipher()).algorithm(ContentEncryptionAlgorithm.AES_GCM);
        assertThat(builder.build().bufferSize()).isEqualTo(64L * 1024 * 1024);
        long max = 68_719_476_704L;
        assertThat(builder.setBufferSize(16).build().bufferSize()).isEqualTo(16L);
        assertThat(builder.setBufferSize(max).build().bufferSize()).isEqualTo(max);
        for (long invalid : new long[]{-1, 0, 15, max + 1, Long.MAX_VALUE}) {
            assertThatThrownBy(() -> builder.setBufferSize(invalid))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("setBufferSize");
        }
    }

    @Test
    void gcmUsesConfiguredResponseBodyLimitForBothEnvelopeFormats() throws Exception {
        MasterCipher master = testRsaMasterCipher();
        byte[] plaintext = new byte[17];
        new Random(42).nextBytes(plaintext);
        OSSEncryptionClient small = gcmClient(master, 32);
        OSSEncryptionClient exact = gcmClient(master, 33);
        small.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .body(BinaryData.fromBytes(plaintext)).build());
        assertThatThrownBy(() -> small.getObject(gcmGetRequest()))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("32 bytes");
        assertThat(readBytes(exact.getObject(gcmGetRequest()).body())).isEqualTo(plaintext);

        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        stored.body[stored.body.length - 1] ^= 1;
        assertThatThrownBy(() -> exact.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("GCM authentication failed");
        stored.body[stored.body.length - 1] ^= 1;

        int size = stored.body.length - 16;
        stored.headers.put(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG, "AES/GCM/NoPadding");
        stored.headers.put(CryptoHeaders.X_OSS_META_CRYPTO_TAG,
                Base64.getEncoder().encodeToString(Arrays.copyOfRange(stored.body, size, stored.body.length)));
        stubClient.objects.put("b/gcm", new StubOSSClient.StoredObject(Arrays.copyOf(stored.body, size), stored.headers));
        assertThatThrownBy(() -> gcmClient(master, 16).getObject(gcmGetRequest()))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("16 bytes");
        assertThat(readBytes(gcmClient(master, 17).getObject(gcmGetRequest()).body())).isEqualTo(plaintext);
    }

    @Test
    void gcmRejectsMissingContentLengthBeforeReadingTheBody() {
        stubClient = new StubOSSClient() {
            @Override
            public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
                GetObjectResult result = super.getObject(request, options);
                Map<String, String> headers = MapUtils.caseInsensitiveMap();
                headers.putAll(result.headers());
                headers.remove("Content-Length");
                return result.toBuilder().headers(headers).innerBody(new InputStream() {
                    @Override
                    public int read() {
                        throw new AssertionError("body without Content-Length must not be read");
                    }
                }).build();
            }
        };
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        putGcmTestObject(gcm);
        assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("requires Content-Length");
    }

    @Test
    void delayedGcmDownloadStreamsBeyondTheConfiguredBufferAndAuthenticatesAtEof() throws Exception {
        AtomicInteger bytesRead = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        stubClient = new StubOSSClient() {
            @Override
            public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
                GetObjectResult result = super.getObject(request, options);
                return result.toBuilder().innerBody(new FilterInputStream(result.body()) {
                    @Override
                    public int read(byte[] buffer, int offset, int length) throws IOException {
                        int count = super.read(buffer, offset, length);
                        if (count > 0) {
                            bytesRead.addAndGet(count);
                        }
                        return count;
                    }

                    @Override
                    public void close() throws IOException {
                        closes.incrementAndGet();
                        super.close();
                    }
                }).build();
            }
        };
        MasterCipher master = testRsaMasterCipher();
        OSSEncryptionClient delayed = delayedGcmClient(master);
        byte[] plaintext = new byte[3 * 8192 + 7];
        new Random(42).nextBytes(plaintext);
        delayed.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .body(BinaryData.fromBytes(plaintext)).build());
        assertThatThrownBy(() -> gcmClient(master, 16).getObject(gcmGetRequest()))
                .isInstanceOf(UnsupportedOperationException.class);
        closes.set(0);

        GetObjectResult result = delayed.getObject(gcmGetRequest());
        assertThat(result.contentLength()).isEqualTo((long) plaintext.length);
        try (InputStream body = result.body()) {
            assertThat(bytesRead.get()).isZero();
            assertThat(body.read()).isEqualTo(plaintext[0] & 0xff);
            assertThat(bytesRead.get()).isPositive().isLessThan(plaintext.length);
            assertThat(readBytes(body)).isEqualTo(Arrays.copyOfRange(plaintext, 1, plaintext.length));
            assertThat(body.read()).isEqualTo(-1);
        }
        assertThat(closes.get()).isEqualTo(1);

        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        stored.body[stored.body.length - 1] ^= 1;
        try (InputStream body = delayed.getObject(gcmGetRequest()).body()) {
            assertThat(body.read()).isEqualTo(plaintext[0] & 0xff);
            assertThatThrownBy(() -> {
                byte[] buffer = new byte[8192];
                while (body.read(buffer) != -1) {
                    // Read through EOF to force tag verification.
                }
            }).isInstanceOf(IOException.class).hasMessageContaining("GCM authentication failed");
        }
        assertThat(closes.get()).isEqualTo(2);
        try (InputStream body = delayed.getObject(gcmGetRequest()).body()) {
            assertThat(body.read()).isEqualTo(plaintext[0] & 0xff);
        }
        assertThat(closes.get()).isEqualTo(3);
    }

    @Test
    void delayedGcmDownloadHandlesEmptyObjectsAndDetachedTags() throws Exception {
        OSSEncryptionClient client = delayedGcmClient(testRsaMasterCipher());
        client.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .body(BinaryData.fromBytes(new byte[0])).build());
        try (InputStream body = client.getObject(gcmGetRequest()).body()) {
            assertThat(body.read()).isEqualTo(-1);
        }
        putGcmTestObject(client);
        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        int size = stored.body.length - 16;
        stored.headers.put(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG, "AES/GCM/NoPadding");
        stored.headers.put(CryptoHeaders.X_OSS_META_CRYPTO_TAG, Base64.getEncoder()
                .encodeToString(Arrays.copyOfRange(stored.body, size, stored.body.length)));
        stubClient.objects.put("b/gcm", new StubOSSClient.StoredObject(Arrays.copyOf(stored.body, size), stored.headers));
        try (InputStream body = client.getObject(gcmGetRequest()).body()) {
            assertThat(readStream(body)).isEqualTo("binary data");
        }
    }

    private OSSEncryptionClient delayedGcmClient(MasterCipher master) {
        return new OSSEncryptionClient(stubClient, EncryptionConfiguration.newBuilder()
                .masterCipher(master).algorithm(ContentEncryptionAlgorithm.AES_GCM)
                .setBufferSize(16).enableDelayedAuthenticationMode(true).build());
    }

    @Test
    void gcmMultipartUsesOneTailTagForShortAndExactLastParts() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        int size = 100 * 1024;
        for (int last : new int[]{11, size}) {
            byte[] input = new byte[size + last];
            new Random(29).nextBytes(input);
            InitiateMultipartUploadResult upload = gcm.initiateMultipartUpload(gcmInitiate(size, input.length));
            String id = upload.initiateMultipartUpload().uploadId();
            UploadPartRequest first = gcmPart(id, 1, BinaryData.fromBytes(Arrays.copyOf(input, size)));
            UploadPartRequest second = gcmPart(id, 2, BinaryData.fromBytes(Arrays.copyOfRange(input, size, input.length)));
            assertThatThrownBy(() -> gcm.uploadPart(upload.cseContext(), second)).hasMessageContaining("in order");
            assertThatThrownBy(() -> gcm.uploadPart(upload.cseContext(), first.toBuilder().key("other").build()))
                    .hasMessageContaining("initiated object");
            Part one = receipt(1, gcm.uploadPart(upload.cseContext(), first).eTag());
            assertThatThrownBy(() -> gcm.uploadPart(upload.cseContext(), first)).hasMessageContaining("in order");
            assertThatThrownBy(() -> gcm.completeMultipartUpload(gcmComplete(id, one))).hasMessageContaining("all parts");
            Part two = receipt(2, gcm.uploadPart(upload.cseContext(), second).eTag());
            List<byte[]> parts = stubClient.multipartStates.get(id).parts;
            assertThat(parts.get(0)).hasSize(size);
            assertThat(parts.get(1)).hasSize(last + 16);
            assertThatThrownBy(() -> gcm.completeMultipartUpload(gcmComplete(id, one, receipt(2, "wrong"))))
                    .hasMessageContaining("does not match");
            gcm.completeMultipartUpload(gcmComplete(id, one, two));
            assertThat(stubClient.getStored("b", "gcm").body).hasSize(input.length + 16);
            assertThat(readBytes(gcm.getObject(gcmGetRequest()).body())).isEqualTo(input);
        }
    }

    @Test
    void gcmMultipartStreamingFailurePreventsReplayAndAllowsAbort() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        InitiateMultipartUploadResult upload = gcm.initiateMultipartUpload(gcmInitiate(16, 16));
        String id = upload.initiateMultipartUpload().uploadId();
        UploadPartRequest lyingBody = gcmPart(id, 1,
                BinaryData.fromStream(new ByteArrayInputStream(new byte[17]), 16L));
        assertThatThrownBy(() -> gcm.uploadPart(upload.cseContext(), lyingBody)).hasRootCauseInstanceOf(IOException.class);
        assertThatThrownBy(() -> gcm.uploadPart(upload.cseContext(),
                gcmPart(id, 1, BinaryData.fromBytes(new byte[16])))).hasMessageContaining("failed");
        gcm.abortMultipartUpload(AbortMultipartUploadRequest.newBuilder().bucket("b").key("gcm").uploadId(id).build());
        assertThat(stubClient.multipartStates).doesNotContainKey(id);
    }

    @Test
    void gcmMultipartRejectsParallelRequestsAndInvalidLayout() {
        java.util.concurrent.atomic.AtomicReference<Runnable> duringUpload = new java.util.concurrent.atomic.AtomicReference<>();
        stubClient = new StubOSSClient() {
            @Override
            public UploadPartResult uploadPart(UploadPartRequest request, OperationOptions options) {
                java.util.concurrent.CompletableFuture.runAsync(duringUpload.get()).join();
                assertThat(request.body().isReplayable()).isFalse();
                assertThat(options.retryMaxAttempts()).contains(1);
                return super.uploadPart(request, options);
            }
        };
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        assertThatThrownBy(() -> gcm.initiateMultipartUpload(gcmInitiate(102401, 102402)))
                .hasMessageContaining("alignment");
        assertThatThrownBy(() -> gcm.initiateMultipartUpload(gcmInitiate(102400, 1L << 36)))
                .hasMessageContaining("Invalid plaintext length");
        InitiateMultipartUploadResult upload = gcm.initiateMultipartUpload(gcmInitiate(16, 16));
        String id = upload.initiateMultipartUpload().uploadId();
        UploadPartRequest part = gcmPart(id, 1, BinaryData.fromBytes(new byte[16]));
        duringUpload.set(() -> assertThatThrownBy(() -> gcm.uploadPart(upload.cseContext(), part))
                .hasMessageContaining("in progress"));
        Part one = receipt(1, gcm.uploadPart(upload.cseContext(), part).eTag());
        gcm.completeMultipartUpload(gcmComplete(id, one));
        assertThat(readBytes(gcm.getObject(gcmGetRequest()).body())).hasSize(16);
    }

    private static InitiateMultipartUploadRequest gcmInitiate(long size, long length) {
        return InitiateMultipartUploadRequest.newBuilder().bucket("b").key("gcm")
                .csePartSize(size).cseDataSize(length).build();
    }

    private static UploadPartRequest gcmPart(String id, long number, BinaryData body) {
        return UploadPartRequest.newBuilder().bucket("b").key("gcm").uploadId(id).partNumber(number).body(body).build();
    }

    private static Part receipt(long number, String etag) {
        return Part.newBuilder().partNumber(number).eTag(etag).build();
    }

    private static CompleteMultipartUploadRequest gcmComplete(String id, Part... parts) {
        return CompleteMultipartUploadRequest.newBuilder().bucket("b").key("gcm").uploadId(id)
                .completeMultipartUpload(CompleteMultipartUpload.newBuilder().parts(Arrays.asList(parts)).build()).build();
    }

    private OSSEncryptionClient gcmClient(MasterCipher masterCipher) {
        return gcmClient(masterCipher, ContentEncryptionAlgorithm.AES_GCM);
    }

    private OSSEncryptionClient gcmClient(MasterCipher masterCipher, ContentEncryptionAlgorithm algorithm) {
        return new OSSEncryptionClient(stubClient, EncryptionConfiguration.newBuilder()
                .masterCipher(masterCipher).algorithm(algorithm).build());
    }

    private OSSEncryptionClient gcmClient(MasterCipher masterCipher, long downloadBufferSize) {
        return new OSSEncryptionClient(stubClient, EncryptionConfiguration.newBuilder()
                .masterCipher(masterCipher).algorithm(ContentEncryptionAlgorithm.AES_GCM)
                .setBufferSize(downloadBufferSize).build());
    }

    private static MasterCipher testRsaMasterCipher() {
        RSAPublicKey pub = RsaMasterCipher.parsePublicKeyFromPem(PUBLIC_KEY_PEM_X509);
        RSAPrivateKey priv = RsaMasterCipher.parsePrivateKeyFromPemPKCS1(PRIVATE_KEY_PEM_PKCS1);
        return RsaMasterCipher.of(new KeyPair(pub, priv), null);
    }

    private static GetObjectRequest gcmGetRequest() {
        return GetObjectRequest.newBuilder().bucket("b").key("gcm").build();
    }

    private static void putGcmTestObject(OSSEncryptionClient client) {
        client.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .body(BinaryData.fromString("binary data")).build());
    }

    @ParameterizedTest
    @EnumSource(value = ContentEncryptionAlgorithm.class, names = {"AES_GCM", "AES_GCM_WITH_KEY_COMMITMENT"})
    void asyncGcmPutAndGetUseOnlyAsyncTransport(ContentEncryptionAlgorithm algorithm) throws Exception {
        boolean committed = algorithm == ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT;
        byte[] input = new byte[8193];
        new Random(43).nextBytes(input);
        Map<String, String> envelope = new HashMap<>();
        ByteArrayOutputStream encrypted = new ByteArrayOutputStream();
        AtomicInteger calls = new AtomicInteger();
        HttpClient http = new HttpClient() {
            @Override
            public boolean supportsAsyncResponseHeadersRead() {
                return true;
            }

            @Override
            public ResponseMessage send(RequestMessage request, RequestContext context) {
                throw new AssertionError("Synchronous transport must not be called");
            }

            @Override
            public CompletableFuture<ResponseMessage> sendAsync(RequestMessage request, RequestContext context) {
                int call = calls.incrementAndGet();
                if (call == 1) {
                    byte[] wire = readBytes(request.body().toStream());
                    assertThat(wire).hasSize(input.length + 16);
                    assertThat(request.headers()).containsEntry(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG,
                            committed ? "AES-256-GCM-HKDF-SHA512-COMMIT-KEY,gcm-commit-v1" : "AES/GCM/NoPadding,gcm-tail-v1")
                            .doesNotContainKeys(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT, CryptoHeaders.X_OSS_META_CRYPTO_TAG);
                    request.headers().forEach((key, value) -> {
                        if (key.startsWith("x-oss-meta-")) {
                            envelope.put(key, value);
                        }
                    });
                    encrypted.write(wire, 0, wire.length);
                    return CompletableFuture.completedFuture(ResponseMessage.newBuilder().statusCode(200).build());
                }
                assertThat(context.get(RequestContext.Key.HTTP_COMPLETION_OPTION))
                        .isEqualTo(RequestContext.HttpCompletionOption.ResponseHeadersRead);
                Map<String, String> headers = new HashMap<>(envelope);
                byte[] wire = encrypted.toByteArray();
                if (call == 3) {
                    headers.put(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG,
                            committed ? CryptoHeaders.GCM_COMMIT_CEK_ALG : "AES/GCM/NoPadding");
                    headers.put(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT,
                            committed ? CryptoHeaders.GCM_COMMIT_V1 : CryptoHeaders.GCM_TAIL_V1);
                } else if (call == 4 && committed) {
                    headers.put(CryptoHeaders.X_OSS_META_CRYPTO_KEY_COMMITMENT,
                            Base64.getEncoder().encodeToString(new byte[28]));
                } else if (call == 4) {
                    headers.put(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG, "AES/GCM/NoPadding");
                    headers.put(CryptoHeaders.X_OSS_META_CRYPTO_TAG, Base64.getEncoder().encodeToString(
                            Arrays.copyOfRange(wire, input.length, wire.length)));
                    wire = Arrays.copyOf(wire, input.length);
                }
                headers.put("Content-Length", Integer.toString(wire.length));
                return CompletableFuture.completedFuture(ResponseMessage.newBuilder().statusCode(200).headers(headers)
                        .body(BinaryData.fromStream(new ByteArrayInputStream(wire))).build());
            }
        };
        OSSAsyncClient raw = OSSAsyncClient.newBuilder().region("cn-hangzhou").httpClient(http)
                .credentialsProvider(new StaticCredentialsProvider("ak", "sk")).build();
        try (OSSEncryptionClient gcm = OSSEncryptionClient.forAsync(raw, EncryptionConfiguration.newBuilder()
                .masterCipher(testRsaMasterCipher()).algorithm(algorithm).build())) {
            PutObjectRequest put = PutObjectRequest.newBuilder().bucket("test-bucket").key("gcm")
                    .body(BinaryData.fromBytes(input)).build();
            assertThat(gcm.putObjectAsync(put).get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            GetObjectRequest get = GetObjectRequest.newBuilder().bucket(put.bucket()).key(put.key()).build();
            for (int i = 0; i < (committed ? 2 : 3); i++) {
                try (GetObjectResult result = gcm.getObjectAsync(get).get(5, TimeUnit.SECONDS)) {
                    assertThat(result.contentLength()).isEqualTo(input.length);
                    assertThat(readBytes(result.body())).isEqualTo(input);
                }
            }
            if (committed) {
                assertThatThrownBy(() -> gcm.getObjectAsync(get).get(5, TimeUnit.SECONDS))
                        .hasCauseInstanceOf(IllegalStateException.class)
                        .hasStackTraceContaining("key commitment validation failed");
            }
            assertThat(calls.get()).isEqualTo(4);
        }
    }

    @Test
    void asyncGcmRejectsNonStreamingTransportBeforeSending() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpClient http = new HttpClient() {
            @Override
            public CompletableFuture<ResponseMessage> sendAsync(RequestMessage request, RequestContext context) {
                requests.incrementAndGet();
                throw new AssertionError("The transport does not support streaming responses");
            }
        };
        OSSAsyncClient raw = OSSAsyncClient.newBuilder().region("cn-hangzhou").httpClient(http)
                .credentialsProvider(new StaticCredentialsProvider("ak", "sk")).build();
        try (OSSEncryptionClient gcm = OSSEncryptionClient.forAsync(raw, EncryptionConfiguration.newBuilder()
                .masterCipher(testRsaMasterCipher()).algorithm(ContentEncryptionAlgorithm.AES_GCM).build())) {
            GetObjectRequest get = GetObjectRequest.newBuilder().bucket("test-bucket").key("gcm").build();
            assertThatThrownBy(() -> gcm.getObjectAsync(get).get(5, TimeUnit.SECONDS))
                    .hasRootCauseInstanceOf(UnsupportedOperationException.class)
                    .hasStackTraceContaining("requires a streaming async transport");
            assertThat(requests.get()).isZero();
        }
    }

    @ParameterizedTest
    @EnumSource(value = ContentEncryptionAlgorithm.class, names = {"AES_GCM", "AES_GCM_WITH_KEY_COMMITMENT"})
    void asyncGcmUsesApacheStreamingForSizeChecksAndDelayedAuthentication(ContentEncryptionAlgorithm algorithm)
            throws Exception {
        byte[] plaintext = new byte[256 * 1024];
        new Random(42).nextBytes(plaintext);
        MasterCipher master = testRsaMasterCipher();
        try (OSSEncryptionClient sync = gcmClient(master, algorithm)) {
            sync.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                    .body(BinaryData.fromBytes(plaintext)).build());
        }
        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        byte[] corrupted = stored.body.clone();
        corrupted[corrupted.length - 1] ^= 1;
        CountDownLatch finishResponse = new CountDownLatch(1);
        CountDownLatch finishDelayed = new CountDownLatch(1);
        CountDownLatch finishEarly = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                String path = exchange.getRequestURI().getPath();
                stored.headers.forEach((key, value) -> {
                    if (key.startsWith("x-oss-meta-")) {
                        exchange.getResponseHeaders().set(key, value);
                    }
                });
                byte[] wire = path.endsWith("/tampered") ? corrupted : stored.body;
                exchange.sendResponseHeaders(200, wire.length);
                OutputStream out = exchange.getResponseBody();
                if (path.endsWith("/slow") || path.endsWith("/delayed") || path.endsWith("/early")) {
                    out.write(wire, 0, 16 * 1024);
                    out.flush();
                    CountDownLatch gate = path.endsWith("/slow") ? finishResponse
                            : path.endsWith("/delayed") ? finishDelayed : finishEarly;
                    if (gate.await(15, TimeUnit.SECONDS)) {
                        out.write(wire, 16 * 1024, wire.length - 16 * 1024);
                    }
                } else if (path.endsWith("/short")) {
                    out.write(wire, 0, 16 * 1024);
                } else {
                    out.write(wire);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        GetObjectRequest get = GetObjectRequest.newBuilder().bucket("local-test-bucket").key("gcm").build();
        GetObjectRequest slow = get.toBuilder().key("slow").build();
        try (OSSEncryptionClient buffered = asyncGcmLocalClient(endpoint, master, algorithm, stored.body.length - 1, false);
             OSSEncryptionClient delayed = asyncGcmLocalClient(endpoint, master, algorithm, 16, true);
             OSSEncryptionClient exact = asyncGcmLocalClient(endpoint, master, algorithm, stored.body.length, false)) {
            assertThatThrownBy(() -> buffered.getObjectAsync(slow).get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(UnsupportedOperationException.class);
            assertThat(finishResponse.getCount()).isEqualTo(1);
            finishResponse.countDown();
            try (GetObjectResult result = delayed.getObjectAsync(get.toBuilder().key("delayed").build())
                    .get(5, TimeUnit.SECONDS)) {
                assertThat(CompletableFuture.supplyAsync(() -> {
                    try {
                        return result.body().read();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }).get(5, TimeUnit.SECONDS)).isEqualTo(plaintext[0] & 0xff);
                assertThat(finishDelayed.getCount()).isEqualTo(1);
                finishDelayed.countDown();
                assertThat(readBytes(result.body())).isEqualTo(Arrays.copyOfRange(plaintext, 1, plaintext.length));
            }
            try (GetObjectResult result = exact.getObjectAsync(get).get(5, TimeUnit.SECONDS)) {
                assertThat(result.contentLength()).isEqualTo(plaintext.length);
                assertThat(readBytes(result.body())).isEqualTo(plaintext);
            }
            try (GetObjectResult result = delayed.getObjectAsync(get.toBuilder().key("tampered").build())
                    .get(5, TimeUnit.SECONDS)) {
                assertThatThrownBy(() -> drain(result.body())).isInstanceOf(IOException.class)
                        .hasMessageContaining("authentication failed");
            }
            try (GetObjectResult result = delayed.getObjectAsync(get.toBuilder().key("short").build())
                    .get(5, TimeUnit.SECONDS)) {
                assertThatThrownBy(() -> drain(result.body())).isInstanceOf(IOException.class);
            }
            try (GetObjectResult result = delayed.getObjectAsync(get.toBuilder().key("early").build())
                    .get(5, TimeUnit.SECONDS)) {
                InputStream body = result.body();
                assertThat(finishEarly.getCount()).isEqualTo(1);
                body.close();
                assertThatThrownBy(body::read).isInstanceOf(IOException.class).hasMessageContaining("closed");
            }
            finishEarly.countDown();
            try (GetObjectResult result = exact.unwrapAsync().getObjectAsync(get).get(5, TimeUnit.SECONDS)) {
                assertThat(readBytes(result.body())).isEqualTo(stored.body);
            }
        } finally {
            finishResponse.countDown();
            finishDelayed.countDown();
            finishEarly.countDown();
            server.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ContentEncryptionAlgorithm.class, names = {"AES_GCM", "AES_GCM_WITH_KEY_COMMITMENT"})
    void asyncMultipartRequiresConsecutivePartsAndMatchingReceipts(ContentEncryptionAlgorithm algorithm) throws Exception {
        OSSAsyncClient raw = new OSSAsyncClient() {
            @Override
            public CompletableFuture<InitiateMultipartUploadResult> initiateMultipartUploadAsync(
                    InitiateMultipartUploadRequest request, OperationOptions options) {
                return CompletableFuture.completedFuture(stubClient.initiateMultipartUpload(request, options));
            }

            @Override
            public CompletableFuture<UploadPartResult> uploadPartAsync(UploadPartRequest request, OperationOptions options) {
                assertThat(options.retryMaxAttempts()).contains(1);
                return CompletableFuture.completedFuture(stubClient.uploadPart(request, options));
            }

            @Override
            public CompletableFuture<CompleteMultipartUploadResult> completeMultipartUploadAsync(
                    CompleteMultipartUploadRequest request, OperationOptions options) {
                assertThat(options.retryMaxAttempts()).contains(1);
                return CompletableFuture.completedFuture(stubClient.completeMultipartUpload(request, options));
            }

            @Override
            public void close() {}
        };
        int partSize = 100 * 1024;
        byte[] plaintext = new byte[partSize + 17];
        new Random(45).nextBytes(plaintext);
        MasterCipher master = testRsaMasterCipher();
        try (OSSEncryptionClient client = OSSEncryptionClient.forAsync(raw, EncryptionConfiguration.newBuilder()
                .algorithm(algorithm).masterCipher(master).build());
             OSSEncryptionClient reader = gcmClient(master, algorithm)) {
            InitiateMultipartUploadResult init = client.initiateMultipartUploadAsync(gcmInitiate(partSize, plaintext.length))
                    .get(5, TimeUnit.SECONDS);
            String id = init.initiateMultipartUpload().uploadId();
            UploadPartRequest first = gcmPart(id, 1, BinaryData.fromBytes(Arrays.copyOf(plaintext, partSize)));
            UploadPartRequest last = gcmPart(id, 2, BinaryData.fromBytes(Arrays.copyOfRange(plaintext, partSize, plaintext.length)));
            assertThatThrownBy(() -> client.uploadPartAsync(init.cseContext(), last).get(5, TimeUnit.SECONDS))
                    .hasStackTraceContaining("in order");
            Part one = receipt(1, client.uploadPartAsync(init.cseContext(), first).get(5, TimeUnit.SECONDS).eTag());
            Part two = receipt(2, client.uploadPartAsync(init.cseContext(), last).get(5, TimeUnit.SECONDS).eTag());
            assertThatThrownBy(() -> client.completeMultipartUploadAsync(gcmComplete(id, one, receipt(2, "wrong")))
                    .get(5, TimeUnit.SECONDS)).hasStackTraceContaining("does not match");
            assertThat(client.completeMultipartUploadAsync(gcmComplete(id, one, two)).get(5, TimeUnit.SECONDS)
                    .statusCode()).isEqualTo(200);
            try (GetObjectResult result = reader.getObject(gcmGetRequest())) {
                assertThat(readBytes(result.body())).isEqualTo(plaintext);
            }
        }
    }

    @Test
    void asyncMultipartRejectsConcurrentPartsAndDoesNotReuseCancelledCipher() throws Exception {
        CompletableFuture<UploadPartResult> pendingPart = new CompletableFuture<>();
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        OSSAsyncClient raw = new OSSAsyncClient() {
            @Override
            public CompletableFuture<InitiateMultipartUploadResult> initiateMultipartUploadAsync(
                    InitiateMultipartUploadRequest request, OperationOptions options) {
                return CompletableFuture.completedFuture(stubClient.initiateMultipartUpload(request, options));
            }

            @Override
            public CompletableFuture<UploadPartResult> uploadPartAsync(UploadPartRequest request, OperationOptions options) {
                attempts.incrementAndGet();
                started.countDown();
                return pendingPart;
            }

            @Override
            public CompletableFuture<AbortMultipartUploadResult> abortMultipartUploadAsync(
                    AbortMultipartUploadRequest request, OperationOptions options) {
                return CompletableFuture.completedFuture(stubClient.abortMultipartUpload(request, options));
            }

            @Override
            public void close() {}
        };
        try (OSSEncryptionClient client = OSSEncryptionClient.forAsync(raw, EncryptionConfiguration.newBuilder()
                .algorithm(ContentEncryptionAlgorithm.AES_GCM).masterCipher(testRsaMasterCipher()).build())) {
            InitiateMultipartUploadResult init = client.initiateMultipartUploadAsync(InitiateMultipartUploadRequest.newBuilder()
                    .bucket("b").key("gcm").csePartSize(16L).cseDataSize(16L).build()).get(5, TimeUnit.SECONDS);
            String uploadId = init.initiateMultipartUpload().uploadId();
            InputStream part = new ByteArrayInputStream(new byte[16]) {
                @Override
                public void close() {
                    closed.incrementAndGet();
                }
            };
            CompletableFuture<UploadPartResult> first = client.uploadPartAsync(init.cseContext(),
                    gcmPart(uploadId, 1, BinaryData.fromStream(part, 16L)));
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            UploadPartRequest duplicate = gcmPart(uploadId, 1, BinaryData.fromBytes(new byte[16]));
            assertThatThrownBy(() -> client.uploadPartAsync(init.cseContext(), duplicate).get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(first.cancel(true)).isTrue();
            assertThat(closed.get()).isEqualTo(1);
            assertThatThrownBy(() -> client.uploadPartAsync(init.cseContext(), duplicate).get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(attempts.get()).isEqualTo(1);
            assertThat(client.abortMultipartUploadAsync(AbortMultipartUploadRequest.newBuilder()
                    .bucket("b").key("gcm").uploadId(uploadId).build()).get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(204);
        }
    }

    private static OSSEncryptionClient asyncGcmLocalClient(String endpoint, MasterCipher master,
                                                           ContentEncryptionAlgorithm algorithm, long bufferSize,
                                                           boolean delayed) {
        OSSAsyncClient raw = OSSAsyncClient.newBuilder().region("cn-hangzhou").endpoint(endpoint).usePathStyle(true)
                .credentialsProvider(new StaticCredentialsProvider("ak", "sk")).build();
        return OSSEncryptionClient.forAsync(raw, EncryptionConfiguration.newBuilder().masterCipher(master)
                .algorithm(algorithm).setBufferSize(bufferSize)
                .enableDelayedAuthenticationMode(delayed).build());
    }

    private static void drain(InputStream input) throws IOException {
        byte[] buf = new byte[8192];
        while (input.read(buf) != -1) {
            // Continue until the stream authenticates or fails.
        }
    }

    @Test
    void putGet_roundTrip_smallData() {
        String plainText = "Hello, client-side encryption!";
        byte[] plainBytes = plainText.getBytes();

        // putObject
        PutObjectRequest putReq = PutObjectRequest.newBuilder()
                .bucket("test-bucket")
                .key("test-object")
                .body(BinaryData.fromStream(new ByteArrayInputStream(plainBytes), (long) plainBytes.length))
                .build();

        encClient.putObject(putReq);

        // Verify stored object has crypto headers
        StubOSSClient.StoredObject stored = stubClient.getStored("test-bucket", "test-object");
        assertThat(stored).isNotNull();
        assertThat(stored.headers).containsKey("x-oss-meta-client-side-encryption-key");
        assertThat(stored.headers).containsKey("x-oss-meta-client-side-encryption-start");
        assertThat(stored.headers).containsKey("x-oss-meta-client-side-encryption-cek-alg");
        assertThat(stored.headers).containsKey("x-oss-meta-client-side-encryption-wrap-alg");
        assertThat(stored.headers.get("x-oss-meta-client-side-encryption-cek-alg")).isEqualTo("AES/CTR/NoPadding");
        assertThat(stored.headers.get("x-oss-meta-client-side-encryption-unencrypted-content-length"))
                .isEqualTo(String.valueOf(plainBytes.length));

        // Encrypted body should differ from plain body
        assertThat(stored.body).isNotEqualTo(plainBytes);

        // getObject - should decrypt
        GetObjectRequest getReq = GetObjectRequest.newBuilder()
                .bucket("test-bucket")
                .key("test-object")
                .build();

        GetObjectResult result = encClient.getObject(getReq);
        String decrypted = readStream(result.body());
        assertThat(decrypted).isEqualTo(plainText);
    }

    @Test
    void putGet_variousSizes() {
        int[] sizes = {0, 1, 15, 16, 17, 31, 32, 33, 100, 255, 256, 1023, 1024, 1025, 4096};
        for (int size : sizes) {
            byte[] data = new byte[size];
            new Random(size).nextBytes(data);
            String key = "obj-" + size;

            encClient.putObject(PutObjectRequest.newBuilder()
                    .bucket("b")
                    .key(key)
                    .body(BinaryData.fromStream(new ByteArrayInputStream(data), (long) data.length))
                    .build());

            GetObjectResult result = encClient.getObject(GetObjectRequest.newBuilder()
                    .bucket("b")
                    .key(key)
                    .build());

            byte[] decrypted = readBytes(result.body());
            assertThat(decrypted).as("size=%d", size).isEqualTo(data);
        }
    }

    @Test
    void putGet_withRange() {
        byte[] plainBytes = new byte[256];
        for (int i = 0; i < plainBytes.length; i++) {
            plainBytes[i] = (byte) (i & 0xFF);
        }

        encClient.putObject(PutObjectRequest.newBuilder()
                .bucket("b")
                .key("range-test")
                .body(BinaryData.fromStream(new ByteArrayInputStream(plainBytes), (long) plainBytes.length))
                .build());

        // Range read: bytes 10-20 (not block-aligned, discardCount = 10)
        GetObjectResult result = encClient.getObject(GetObjectRequest.newBuilder()
                .bucket("b")
                .key("range-test")
                .range("bytes=10-20")
                .build());

        byte[] decrypted = readBytes(result.body());
        byte[] expected = Arrays.copyOfRange(plainBytes, 10, 21);
        assertThat(decrypted).isEqualTo(expected);

        // Content-Length should be adjusted: 11 bytes (21 - 10 discard)
        assertThat(result.contentLength()).isEqualTo(11L);
        // Content-Range should be adjusted: start shifted by discardCount
        assertThat(result.contentRange()).isEqualTo("bytes 10-20/256");
    }

    @Test
    void putGet_withRange_caseInsensitiveHeaders() {
        byte[] plainBytes = new byte[256];
        for (int i = 0; i < plainBytes.length; i++) {
            plainBytes[i] = (byte) (i & 0xFF);
        }

        // Use a stub that returns lowercase header keys
        LowercaseHeaderStubClient lowercaseStub = new LowercaseHeaderStubClient();
        RSAPublicKey pub = RsaMasterCipher.parsePublicKeyFromPem(PUBLIC_KEY_PEM_X509);
        RSAPrivateKey priv = RsaMasterCipher.parsePrivateKeyFromPemPKCS1(PRIVATE_KEY_PEM_PKCS1);
        MasterCipher masterCipher = RsaMasterCipher.of(new KeyPair(pub, priv), null);
        EncryptionConfiguration encConfig = EncryptionConfiguration.newBuilder()
                .masterCipher(masterCipher)
                .build();
        OSSEncryptionClient encClient = new OSSEncryptionClient(lowercaseStub, encConfig);

        encClient.putObject(PutObjectRequest.newBuilder()
                .bucket("b")
                .key("lowercase-test")
                .body(BinaryData.fromStream(new ByteArrayInputStream(plainBytes), (long) plainBytes.length))
                .build());

        // Range read: bytes=10-20 (not block-aligned, discardCount = 10)
        GetObjectResult result = encClient.getObject(GetObjectRequest.newBuilder()
                .bucket("b")
                .key("lowercase-test")
                .range("bytes=10-20")
                .build());

        byte[] decrypted = readBytes(result.body());
        byte[] expected = Arrays.copyOfRange(plainBytes, 10, 21);
        assertThat(decrypted).isEqualTo(expected);

        // Server returned lowercase "content-length" / "content-range"
        // Encryption client should still adjust them correctly
        assertThat(result.contentLength()).isEqualTo(11L);
        assertThat(result.contentRange()).isEqualTo("bytes 10-20/256");

        // Direct header access should work with any case (case-insensitive map)
        assertThat(result.headers().get("content-length")).isEqualTo("11");
        assertThat(result.headers().get("Content-Length")).isEqualTo("11");
        assertThat(result.headers().get("CONTENT-LENGTH")).isEqualTo("11");
        assertThat(result.headers().get("content-range")).isEqualTo("bytes 10-20/256");
        assertThat(result.headers().get("Content-Range")).isEqualTo("bytes 10-20/256");
    }

    @Test
    void putGet_withAlignedRange_noHeaderAdjustment() {
        byte[] plainBytes = new byte[256];
        for (int i = 0; i < plainBytes.length; i++) {
            plainBytes[i] = (byte) (i & 0xFF);
        }

        encClient.putObject(PutObjectRequest.newBuilder()
                .bucket("b")
                .key("aligned-range-test")
                .body(BinaryData.fromStream(new ByteArrayInputStream(plainBytes), (long) plainBytes.length))
                .build());

        // Range read: bytes=16-31 (block-aligned, discardCount = 0)
        GetObjectResult result = encClient.getObject(GetObjectRequest.newBuilder()
                .bucket("b")
                .key("aligned-range-test")
                .range("bytes=16-31")
                .build());

        byte[] decrypted = readBytes(result.body());
        byte[] expected = Arrays.copyOfRange(plainBytes, 16, 32);
        assertThat(decrypted).isEqualTo(expected);

        // Content-Length: 16 bytes, no adjustment needed
        assertThat(result.contentLength()).isEqualTo(16L);
        assertThat(result.contentRange()).isEqualTo("bytes 16-31/256");
    }

    @Test
    void multipart_partSizeNotAligned_throwsException() {
        assertThatThrownBy(() -> encClient.initiateMultipartUpload(
                InitiateMultipartUploadRequest.newBuilder()
                        .bucket("b")
                        .key("k")
                        .csePartSize(100L)  // not 16-byte aligned
                        .cseDataSize(200L)
                        .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("16");
    }

    @Test
    void multipart_missingPartSize_throwsException() {
        assertThatThrownBy(() -> encClient.initiateMultipartUpload(
                InitiateMultipartUploadRequest.newBuilder()
                        .bucket("b")
                        .key("k")
                        .cseDataSize(200L)
                        .build()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void multipart_roundTrip() {
        long partSize = 160; // 10 * 16 bytes, aligned
        byte[] part1 = new byte[(int) partSize];
        byte[] part2 = new byte[(int) partSize];
        new Random(1).nextBytes(part1);
        new Random(2).nextBytes(part2);

        InitiateMultipartUploadResult initResult = encClient.initiateMultipartUpload(
                InitiateMultipartUploadRequest.newBuilder()
                        .bucket("b")
                        .key("multipart-obj")
                        .csePartSize(partSize)
                        .cseDataSize(partSize * 2)
                        .build());
        assertThat(initResult).isNotNull();
        assertThat(initResult.cseContext()).isNotNull();
        assertThat(initResult.cseContext().partSize()).isEqualTo(partSize);
        String uploadId = initResult.initiateMultipartUpload().uploadId();

        encClient.uploadPart(initResult.cseContext(), UploadPartRequest.newBuilder()
                .bucket("b").key("multipart-obj").uploadId(uploadId).partNumber(1L)
                .body(BinaryData.fromStream(new ByteArrayInputStream(part1), (long) part1.length))
                .build());

        encClient.uploadPart(initResult.cseContext(), UploadPartRequest.newBuilder()
                .bucket("b").key("multipart-obj").uploadId(uploadId).partNumber(2L)
                .body(BinaryData.fromStream(new ByteArrayInputStream(part2), (long) part2.length))
                .build());

        encClient.completeMultipartUpload(CompleteMultipartUploadRequest.newBuilder()
                .bucket("b").key("multipart-obj").uploadId(uploadId)
                .build());

        // Verify: download and decrypt
        GetObjectResult result = encClient.getObject(GetObjectRequest.newBuilder()
                .bucket("b").key("multipart-obj").build());
        byte[] decrypted = readBytes(result.body());
        byte[] expected = new byte[part1.length + part2.length];
        System.arraycopy(part1, 0, expected, 0, part1.length);
        System.arraycopy(part2, 0, expected, part1.length, part2.length);
        assertThat(decrypted).isEqualTo(expected);
    }

    @Test
    void unwrap_returnsInnerClient() {
        assertThat(encClient.unwrap()).isSameAs(stubClient);
    }

    // ==================== Helpers ====================

    private static String readStream(InputStream is) {
        try {
            return new String(readBytes(is));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static byte[] readBytes(InputStream is) {
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[1024];
            int n;
            while ((n = is.read(tmp)) != -1) {
                buf.write(tmp, 0, n);
            }
            return buf.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    // ==================== Stub OSSClient ====================

    /**
     * Minimal in-memory OSSClient stub for testing encryption client.
     */
    static class StubOSSClient implements OSSClient {

        final Map<String, StoredObject> objects = new ConcurrentHashMap<>();
        final Map<String, MultipartState> multipartStates = new ConcurrentHashMap<>();
        private int uploadIdCounter = 0;

        static class StoredObject {
            final byte[] body;
            final Map<String, String> headers;

            StoredObject(byte[] body, Map<String, String> headers) {
                this.body = body;
                this.headers = headers;
            }
        }

        static class MultipartState {
            final List<byte[]> parts = new ArrayList<>();
            final Map<String, String> headers;

            MultipartState(Map<String, String> headers) {
                this.headers = headers;
            }
        }

        StoredObject getStored(String bucket, String key) {
            return objects.get(bucket + "/" + key);
        }

        @Override
        public PutObjectResult putObject(PutObjectRequest request, OperationOptions options) {
            byte[] body = readBytes(request.body());
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            if (request.metadata() != null) {
                request.metadata().forEach((k, v) -> headers.put("x-oss-meta-" + k, v));
            }
            // Also copy any headers set directly
            if (request.headers() != null) {
                headers.putAll(request.headers());
            }
            objects.put(request.bucket() + "/" + request.key(), new StoredObject(body, headers));
            return PutObjectResult.newBuilder()
                    .statusCode(200)
                    .headers(MapUtils.caseInsensitiveMap())
                    .build();
        }

        @Override
        public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
            StoredObject obj = objects.get(request.bucket() + "/" + request.key());
            if (obj == null) {
                throw new RuntimeException("Object not found: " + request.bucket() + "/" + request.key());
            }

            byte[] body = obj.body;
            Map<String, String> respHeaders = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            respHeaders.putAll(obj.headers);
            respHeaders.put("Content-Length", String.valueOf(body.length));

            // Handle range
            if (request.range() != null) {
                String range = request.range();
                if (range.startsWith("bytes=")) {
                    String rangeSpec = range.substring(6);
                    String[] parts = rangeSpec.split("-", 2);
                    int start = parts[0].isEmpty() ? 0 : Integer.parseInt(parts[0]);
                    int end = parts[1].isEmpty() ? body.length - 1 : Integer.parseInt(parts[1]);
                    body = Arrays.copyOfRange(body, start, end + 1);
                    respHeaders.put("Content-Length", String.valueOf(body.length));
                    respHeaders.put("Content-Range",
                            "bytes " + start + "-" + end + "/" + obj.body.length);
                }
            }

            return GetObjectResult.newBuilder()
                    .statusCode(200)
                    .headers(respHeaders)
                    .innerBody(new ByteArrayInputStream(body))
                    .build();
        }

        @Override
        public InitiateMultipartUploadResult initiateMultipartUpload(
                InitiateMultipartUploadRequest request, OperationOptions options) {
            String uploadId = "upload-" + (++uploadIdCounter);
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            if (request.metadata() != null) {
                request.metadata().forEach((k, v) -> headers.put("x-oss-meta-" + k, v));
            }
            if (request.headers() != null) {
                headers.putAll(request.headers());
            }
            multipartStates.put(uploadId, new MultipartState(headers));

            InitiateMultipartUpload imu = InitiateMultipartUpload.newBuilder()
                    .bucket(request.bucket())
                    .key(request.key())
                    .uploadId(uploadId)
                    .build();

            return InitiateMultipartUploadResult.newBuilder()
                    .statusCode(200)
                    .headers(MapUtils.caseInsensitiveMap())
                    .innerBody(imu)
                    .build();
        }

        @Override
        public UploadPartResult uploadPart(UploadPartRequest request, OperationOptions options) {
            MultipartState state = multipartStates.get(request.uploadId());
            if (state == null) {
                throw new RuntimeException("Upload not found: " + request.uploadId());
            }
            byte[] body = readBytes(request.body());
            // Store part at correct index
            int partIdx = (int) (request.partNumber() - 1);
            while (state.parts.size() <= partIdx) {
                state.parts.add(null);
            }
            state.parts.set(partIdx, body);

            return UploadPartResult.newBuilder()
                    .statusCode(200)
                    .headers(Collections.singletonMap("ETag", "part-" + request.partNumber()))
                    .build();
        }

        @Override
        public CompleteMultipartUploadResult completeMultipartUpload(
                CompleteMultipartUploadRequest request, OperationOptions options) {
            MultipartState state = multipartStates.remove(request.uploadId());
            if (state == null) {
                throw new RuntimeException("Upload not found: " + request.uploadId());
            }
            // Concatenate parts
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            for (byte[] part : state.parts) {
                if (part != null) {
                    buf.write(part, 0, part.length);
                }
            }
            objects.put(request.bucket() + "/" + request.key(),
                    new StoredObject(buf.toByteArray(), state.headers));

            return CompleteMultipartUploadResult.newBuilder()
                    .statusCode(200)
                    .headers(MapUtils.caseInsensitiveMap())
                    .build();
        }

        @Override
        public AbortMultipartUploadResult abortMultipartUpload(
                AbortMultipartUploadRequest request, OperationOptions options) {
            multipartStates.remove(request.uploadId());
            return AbortMultipartUploadResult.newBuilder()
                    .statusCode(204)
                    .headers(MapUtils.caseInsensitiveMap())
                    .build();
        }

        @Override
        public void close() {
        }

        private static byte[] readBytes(BinaryData body) {
            if (body == null) return new byte[0];
            try (InputStream is = body.toStream()) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] tmp = new byte[1024];
                int n;
                while ((n = is.read(tmp)) != -1) {
                    buf.write(tmp, 0, n);
                }
                return buf.toByteArray();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    /**
     * Stub that returns lowercase header keys to test case-insensitive handling.
     */
    static class LowercaseHeaderStubClient extends StubOSSClient {
        @Override
        public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
            StoredObject obj = objects.get(request.bucket() + "/" + request.key());
            if (obj == null) {
                throw new RuntimeException("Object not found: " + request.bucket() + "/" + request.key());
            }

            byte[] body = obj.body;
            Map<String, String> respHeaders = MapUtils.caseInsensitiveMap();
            respHeaders.putAll(obj.headers);
            respHeaders.put("content-length", String.valueOf(body.length));

            // Handle range
            if (request.range() != null) {
                String range = request.range();
                if (range.startsWith("bytes=")) {
                    String rangeSpec = range.substring(6);
                    String[] parts = rangeSpec.split("-", 2);
                    int start = parts[0].isEmpty() ? 0 : Integer.parseInt(parts[0]);
                    int end = parts[1].isEmpty() ? body.length - 1 : Integer.parseInt(parts[1]);
                    body = Arrays.copyOfRange(body, start, end + 1);
                    respHeaders.put("content-length", String.valueOf(body.length));
                    respHeaders.put("content-range",
                            "bytes " + start + "-" + end + "/" + obj.body.length);
                }
            }

            return GetObjectResult.newBuilder()
                    .statusCode(200)
                    .headers(respHeaders)
                    .innerBody(new ByteArrayInputStream(body))
                    .build();
        }
    }
}
