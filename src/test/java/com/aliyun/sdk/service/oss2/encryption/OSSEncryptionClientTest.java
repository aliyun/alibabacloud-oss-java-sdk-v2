package com.aliyun.sdk.service.oss2.encryption;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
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
import com.aliyun.sdk.service.oss2.transport.apache4client.Apache4HttpClient;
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
                            "AES-256-GCM-HKDF-SHA512-COMMIT-KEY,gcm-commit-v2")
                    .doesNotContainKeys(CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID, CryptoHeaders.X_OSS_META_CRYPTO_KEY_COMMITMENT,
                            CryptoHeaders.X_OSS_META_CRYPTO_FORMAT, CryptoHeaders.X_OSS_META_CRYPTO_TAG);
            String[] start = commitmentStart(first.headers);
            byte[] messageId = Base64.getDecoder().decode(start[0]);
            byte[] commitment = Base64.getDecoder().decode(start[1]);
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
            assertThat(commitmentStart(second.headers)[0]).isNotEqualTo(start[0]);
            assertThat(master.decrypt(Base64.getDecoder().decode(second.headers.get(CryptoHeaders.X_OSS_META_CRYPTO_KEY))))
                    .isNotEqualTo(dataKey);
            try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                assertThat(readBytes(result.body())).isEqualTo(plaintext);
            }
            Map<String, String> currentHeaders = new HashMap<>(second.headers);
            useLegacyCommitmentEnvelope(second.headers, false);
            assertThatThrownBy(() -> client.getObject(gcmGetRequest()))
                    .hasMessageContaining("Unsupported GCM envelope metadata");
            second.headers.clear();
            second.headers.putAll(currentHeaders);
            second.headers.put(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG, CryptoHeaders.GCM_COMMIT_CEK_ALG + ",gcm-commit-v1");
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("Unknown GCM envelope format");
            second.headers.putAll(currentHeaders);
            second.body[second.body.length - 1] ^= 1;
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("GCM authentication failed");
        }
    }

    private static String[] commitmentStart(Map<String, String> headers) {
        String start = headers.get(CryptoHeaders.X_OSS_META_CRYPTO_IV);
        String[] fields = start.split(",", -1);
        assertThat(fields).hasSize(2);
        return fields;
    }

    private static void useLegacyCommitmentEnvelope(Map<String, String> headers, boolean standaloneFormat) {
        String[] fields = commitmentStart(headers);
        headers.remove(CryptoHeaders.X_OSS_META_CRYPTO_IV);
        headers.put(CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID, fields[0]);
        headers.put(CryptoHeaders.X_OSS_META_CRYPTO_KEY_COMMITMENT, fields[1]);
        headers.put(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG, CryptoHeaders.GCM_COMMIT_CEK_ALG
                + (standaloneFormat ? "" : ",gcm-commit-v1"));
        if (standaloneFormat) {
            headers.put(CryptoHeaders.X_OSS_META_CRYPTO_FORMAT, "gcm-commit-v1");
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
                .enablePostDownloadAuthentication(delayed).build());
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
            String start = CryptoHeaders.X_OSS_META_CRYPTO_IV;
            String[] original = commitmentStart(headers);
            String[] swapped = commitmentStart(other);
            headers.put(start, swapped[0] + "," + original[1]);
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment validation failed");
            headers.put(start, original[0] + "," + swapped[1]);
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment validation failed");
            headers.put(start, original[0] + ",?");
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment value");
            headers.remove(start);
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment start");
            headers.put(start, String.join(",", original));
            headers.put(CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID, original[0]);
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("Unsupported GCM envelope metadata");
            headers.remove(CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID);
            assertThatThrownBy(() -> legacy.getObject(gcmGetRequest())).hasMessageContaining("requires AES-GCM with key commitment");
            assertThatThrownBy(() -> ctr.getObject(gcmGetRequest())).hasMessageContaining("AES-CTR");
            putGcmTestObject(legacy);
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("key commitment is required");
            assertThat(closed.get()).isEqualTo(9);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ContentEncryptionAlgorithm.class, names = {"AES_GCM", "AES_GCM_WITH_KEY_COMMITMENT"})
    void postDownloadRequiresExplicitAuthentication(ContentEncryptionAlgorithm algorithm, @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
            throws Exception {
        for (java.security.Provider provider : Arrays.asList(java.security.Security.getProvider("SunJCE"),
                new org.bouncycastle.jce.provider.BouncyCastleProvider())) {
            MasterCipher master = testRsaMasterCipher();
            try (OSSEncryptionClient client = new OSSEncryptionClient(stubClient, EncryptionConfiguration.newBuilder()
                    .masterCipher(master).algorithm(algorithm).enablePostDownloadAuthentication(true)
                    .setBufferSize(16).cryptoConfig(new CryptoConfiguration().withContentCryptoProvider(provider)).build())) {
                for (int length : new int[]{0, 17, 8193}) {
                    byte[] input = new byte[length];
                    new Random(length).nextBytes(input);
                    client.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                            .body(BinaryData.fromBytes(input)).build());
                    StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
                    java.nio.file.Path target = directory.resolve("verified");
                    java.nio.file.Files.write(target, new byte[]{42});
                    try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                        VerifiableInputStream body = (VerifiableInputStream) result.body();
                        assertThatThrownBy(body::verify).isInstanceOf(IOException.class).hasMessageContaining("EOF");
                        GcmDownloads.ensureWrite(body, target);
                        body.verify();
                        assertThat(java.nio.file.Files.readAllBytes(target)).isEqualTo(input);
                    }
                    stored.body[stored.body.length - 1] ^= 1;
                    try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                        VerifiableInputStream body = (VerifiableInputStream) result.body();
                        assertThat(readBytes(body)).isEqualTo(input);
                        assertThatThrownBy(body::verify).isInstanceOf(IOException.class).hasMessageContaining("authentication failed");
                        assertThatThrownBy(body::verify).isInstanceOf(IOException.class).hasMessageContaining("authentication failed");
                    }
                    java.nio.file.Files.write(target, new byte[]{42});
                    try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                        assertThatThrownBy(() -> GcmDownloads.ensureWrite((VerifiableInputStream) result.body(), target))
                                .isInstanceOf(IOException.class).hasMessageContaining("authentication failed");
                        assertThat(java.nio.file.Files.readAllBytes(target)).containsExactly((byte) 42);
                    }
                    try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(directory)) {
                        assertThat(files.toArray()).containsExactly(target);
                    }
                    try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                        VerifiableInputStream body = (VerifiableInputStream) result.body();
                        body.close();
                        assertThatThrownBy(body::verify).isInstanceOf(IOException.class).hasMessageContaining("EOF");
                    }
                }
            }
        }
    }

    @Test
    void ensureWriteRejectsConsumedStreamsAndCleansUpAfterFailedMove(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        java.nio.file.Path target = directory.resolve("existing");
        java.nio.file.Files.write(target, new byte[]{42});
        java.nio.file.Path nonEmpty = java.nio.file.Files.createDirectory(directory.resolve("non-empty"));
        java.nio.file.Path child = nonEmpty.resolve("keep");
        java.nio.file.Files.write(child, new byte[]{43});
        try (OSSEncryptionClient client = new OSSEncryptionClient(stubClient, EncryptionConfiguration.newBuilder()
                .masterCipher(testRsaMasterCipher()).algorithm(ContentEncryptionAlgorithm.AES_GCM)
                .enablePostDownloadAuthentication(true).build())) {
            putGcmTestObject(client);
            for (boolean eof : new boolean[]{false, true}) {
                try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                    VerifiableInputStream stream = (VerifiableInputStream) result.body();
                    if (eof) {
                        drain(stream);
                        stream.verify();
                    } else {
                        assertThat(stream.read()).isNotEqualTo(-1);
                    }
                    assertThatThrownBy(() -> GcmDownloads.ensureWrite(stream, target))
                            .isInstanceOf(IOException.class).hasMessageContaining("unread download stream");
                }
                assertThat(java.nio.file.Files.readAllBytes(target)).containsExactly((byte) 42);
            }
            try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                assertThatThrownBy(() -> GcmDownloads.ensureWrite((VerifiableInputStream) result.body(), nonEmpty))
                        .isInstanceOf(IOException.class);
            }
            assertThat(java.nio.file.Files.readAllBytes(child)).containsExactly((byte) 43);
            try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(directory)) {
                assertThat(files.toArray()).containsExactlyInAnyOrder(target, nonEmpty);
            }
        }
    }

    @Test
    void postDownloadAbortPropagatesAndPreventsVerification() throws Exception {
        MasterCipher master = testRsaMasterCipher();
        try (OSSEncryptionClient writer = gcmClient(master)) {
            putGcmTestObject(writer);
        }
        AtomicInteger aborts = new AtomicInteger();
        OSSClient transport = new StubOSSClient() {
            @Override
            public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
                GetObjectResult raw = stubClient.getObject(request, options);
                return raw.toBuilder().innerBody(com.aliyun.sdk.service.oss2.transport.AbortableInputStream
                        .create(raw.body(), aborts::incrementAndGet)).build();
            }
        };
        try (OSSEncryptionClient reader = new OSSEncryptionClient(transport, EncryptionConfiguration.newBuilder()
                .masterCipher(master).algorithm(ContentEncryptionAlgorithm.AES_GCM)
                .enablePostDownloadAuthentication(true).build())) {
            for (boolean eof : new boolean[]{false, true}) {
                try (GetObjectResult result = reader.getObject(gcmGetRequest())) {
                    VerifiableInputStream stream = (VerifiableInputStream) result.body();
                    if (eof) {
                        drain(stream);
                    } else {
                        assertThat(stream.read()).isNotEqualTo(-1);
                    }
                    result.abort();
                    result.abort();
                    assertThatThrownBy(stream::verify).isInstanceOf(IOException.class).hasMessageContaining("aborted");
                    assertThatThrownBy(stream::read).isInstanceOf(IOException.class).hasMessageContaining("aborted");
                }
            }
            assertThat(aborts.get()).isEqualTo(2);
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
    void gcmRejectsDraftHeadersAndRequiresFormatSuffix() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        putGcmTestObject(gcm);
        Map<String, String> headers = stubClient.getStored("b", "gcm").headers;
        for (String header : Arrays.asList(CryptoHeaders.X_OSS_META_CRYPTO_TAG, CryptoHeaders.X_OSS_META_CRYPTO_FORMAT,
                CryptoHeaders.X_OSS_META_CRYPTO_MESSAGE_ID, CryptoHeaders.X_OSS_META_CRYPTO_KEY_COMMITMENT)) {
            headers.put(header, "unused");
            assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unsupported GCM envelope metadata");
            headers.remove(header);
        }
        for (String algorithm : Arrays.asList("AES/GCM/NoPadding,future-version", "AES/GCM/NoPadding")) {
            headers.put(CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG, algorithm);
            assertThatThrownBy(() -> gcm.getObject(gcmGetRequest()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown GCM envelope format");
        }
    }

    @Test
    void gcmRejectsMalformedAlgorithmFormats() {
        OSSEncryptionClient gcm = gcmClient(testRsaMasterCipher());
        putGcmTestObject(gcm);
        Map<String, String> headers = stubClient.getStored("b", "gcm").headers;
        String algorithm = CryptoHeaders.X_OSS_META_CRYPTO_CEK_ALG;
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
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown GCM envelope format");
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

    @ParameterizedTest
    @EnumSource(value = ContentEncryptionAlgorithm.class, names = {"AES_GCM", "AES_GCM_WITH_KEY_COMMITMENT"})
    void gcmUsesConfiguredResponseBodyLimitForBothEnvelopeFormats(ContentEncryptionAlgorithm algorithm) throws Exception {
        MasterCipher master = testRsaMasterCipher();
        byte[] plaintext = new byte[17];
        new Random(42).nextBytes(plaintext);
        OSSEncryptionClient small = gcmClient(master, algorithm, 32);
        OSSEncryptionClient exact = gcmClient(master, algorithm, 33);
        small.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                .body(BinaryData.fromBytes(plaintext)).build());
        assertThatThrownBy(() -> small.getObject(gcmGetRequest()))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("32 bytes");
        assertThat(readBytes(exact.getObject(gcmGetRequest()).body())).isEqualTo(plaintext);

        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        stored.body[stored.body.length - 1] ^= 1;
        assertThatThrownBy(() -> exact.getObject(gcmGetRequest()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("GCM authentication failed");

    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"1024, false", "65536, false", "1024, true", "65536, true"})
    void syncGcmRejectsOversizedApacheResponse(int size, boolean apache4) throws Exception {
        MasterCipher master = testRsaMasterCipher();
        byte[] plaintext = new byte[size];
        new Random(42).nextBytes(plaintext);
        try (OSSEncryptionClient writer = gcmClient(master)) {
            writer.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                    .body(BinaryData.fromBytes(plaintext)).build());
        }
        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        CountDownLatch headersSent = new CountDownLatch(1);
        CountDownLatch sendBody = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                stored.headers.forEach((key, value) -> {
                    if (key.startsWith("x-oss-meta-")) {
                        exchange.getResponseHeaders().set(key, value);
                    }
                });
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null) {
                    if (!range.equals("bytes=16-")
                            || !"standard".equals(exchange.getRequestHeaders().getFirst("x-oss-range-behavior"))) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    exchange.getResponseHeaders().set("Content-Range", "bytes 16-" + (stored.body.length - 1) + "/" + stored.body.length);
                    exchange.sendResponseHeaders(206, stored.body.length - 16);
                    exchange.getResponseBody().write(stored.body, 16, stored.body.length - 16);
                    return;
                }
                exchange.sendResponseHeaders(200, stored.body.length);
                if (exchange.getRequestURI().getPath().endsWith("/slow")) {
                    headersSent.countDown();
                    if (!sendBody.await(15, TimeUnit.SECONDS)) {
                        return;
                    }
                }
                exchange.getResponseBody().write(stored.body);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        GetObjectRequest get = GetObjectRequest.newBuilder().bucket("local-test-bucket").key("gcm").build();
        try (Apache4HttpClient transport = apache4 ? Apache4HttpClient.createDefault() : null;
             OSSEncryptionClient bounded = syncGcmLocalClient(endpoint, master, stored.body.length - 1L, transport);
             OSSEncryptionClient exact = syncGcmLocalClient(endpoint, master, stored.body.length, transport)) {
            if (size > 32768) {
                try {
                    CompletableFuture<Void> rejected = CompletableFuture.runAsync(() ->
                            assertThatThrownBy(() -> bounded.getObject(get.toBuilder().key("slow").build()))
                                    .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("configured buffer size"));
                    assertThat(headersSent.await(5, TimeUnit.SECONDS)).isTrue();
                    rejected.get(5, TimeUnit.SECONDS);
                } finally {
                    sendBody.countDown();
                }
            } else {
                assertThatThrownBy(() -> bounded.getObject(get))
                        .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("configured buffer size");
            }
            try (GetObjectResult result = exact.getObject(get)) {
                assertThat(readBytes(result.body())).isEqualTo(plaintext);
            }
            try (GetObjectResult result = exact.unwrap().getObject(get)) {
                assertThat(readBytes(result.body())).isEqualTo(stored.body);
            }
            try (GetObjectResult result = exact.getObject(get.toBuilder().range("bytes=17-").build())) {
                assertThat(result.statusCode()).isEqualTo(206);
                assertThat(result.contentLength()).isEqualTo(size - 17L);
                assertThat(result.contentRange()).isEqualTo("bytes 17-" + (size - 1) + "/" + size);
                assertThat(readBytes(result.body())).isEqualTo(Arrays.copyOfRange(plaintext, 17, size));
            }
        } finally {
            sendBody.countDown();
            server.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ContentEncryptionAlgorithm.class, names = {"AES_GCM", "AES_GCM_WITH_KEY_COMMITMENT"})
    void gcmRangeReturnsOnlyRequestedPlaintext(ContentEncryptionAlgorithm algorithm) throws Exception {
        byte[] plaintext = new byte[17003];
        new Random(42).nextBytes(plaintext);
        try (OSSEncryptionClient client = gcmRangeClient(stubClient, algorithm)) {
            client.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                    .body(BinaryData.fromBytes(plaintext)).build());
            StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
            stored.body[stored.body.length - 1] ^= 1;
            for (String[] bounds : new String[][]{
                    {"0-0", "0", "0"}, {"15-36", "15", "36"}, {"4111-13509", "4111", "13509"},
                    {"17002-", "17002", "17002"}, {"17001-999999", "17001", "17002"}, {"0-", "0", "17002"}}) {
                int start = Integer.parseInt(bounds[1]);
                int end = Integer.parseInt(bounds[2]);
                try (GetObjectResult result = client.getObject(gcmGetRequest().toBuilder().range("bytes=" + bounds[0]).build())) {
                    assertThat(result.statusCode()).isEqualTo(206);
                    assertThat(result.contentLength()).isEqualTo(end - start + 1L);
                    assertThat(result.contentRange()).isEqualTo("bytes " + start + "-" + end + "/" + plaintext.length);
                    assertThat(result.body()).isNotInstanceOf(VerifiableInputStream.class);
                    assertThat(result.body().read()).isEqualTo(plaintext[start] & 0xff);
                    assertThat(readBytes(result.body())).isEqualTo(Arrays.copyOfRange(plaintext, start + 1, end + 1));
                }
            }
            assertThatThrownBy(() -> client.getObject(gcmGetRequest())).hasMessageContaining("GCM authentication failed");
            assertThatThrownBy(() -> client.getObject(gcmGetRequest().toBuilder().range("bytes=17003-").build()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("beyond the end");
            if (algorithm == ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT) {
                String[] fields = commitmentStart(stored.headers);
                byte[] commitment = Base64.getDecoder().decode(fields[1]);
                commitment[0] ^= 1;
                stored.headers.put(CryptoHeaders.X_OSS_META_CRYPTO_IV,
                        fields[0] + "," + Base64.getEncoder().encodeToString(commitment));
                assertThatThrownBy(() -> client.getObject(gcmGetRequest().toBuilder().range("bytes=15-36").build()))
                        .hasMessageContaining("key commitment validation failed");
            }
        }
    }

    @Test
    void gcmRangeReadsLazilyAndDoesNotConsumeTheTag() throws Exception {
        byte[] plaintext = new byte[45];
        new Random(42).nextBytes(plaintext);
        try (OSSEncryptionClient writer = gcmClient(testRsaMasterCipher())) {
            writer.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                    .body(BinaryData.fromBytes(plaintext)).build());
        }
        StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
        ByteArrayInputStream wireBody = new ByteArrayInputStream(Arrays.copyOfRange(stored.body, 16, stored.body.length));
        AtomicInteger aborts = new AtomicInteger();
        OSSClient transport = new StubOSSClient() {
            @Override
            public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
                assertThat(request.range()).isEqualTo("bytes=16-");
                assertThat(request.headers()).containsEntry("x-oss-range-behavior", "standard");
                return stubClient.getObject(request, options).toBuilder().innerBody(
                        com.aliyun.sdk.service.oss2.transport.AbortableInputStream.create(wireBody, aborts::incrementAndGet)).build();
            }
        };
        GetObjectRequest request = gcmGetRequest().toBuilder().header("rAnGe", "bytes=17-").build();
        try (OSSEncryptionClient client = gcmRangeClient(transport, ContentEncryptionAlgorithm.AES_GCM);
             GetObjectResult result = client.getObject(request)) {
            assertThat(wireBody.available()).isEqualTo(stored.body.length - 16);
            assertThat(result.body().read(new byte[0])).isZero();
            assertThat(wireBody.available()).isEqualTo(stored.body.length - 16);
            assertThat(readBytes(result.body())).isEqualTo(Arrays.copyOfRange(plaintext, 17, 45));
            assertThat(wireBody.available()).isEqualTo(16);
            assertThat(request.range()).isEqualTo("bytes=17-");
        }
        assertThat(aborts.get()).isEqualTo(1);
    }

    @Test
    void gcmRangeRejectsInvalidResponsesAndTruncation() throws Exception {
        try (OSSEncryptionClient writer = gcmClient(testRsaMasterCipher())) {
            writer.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                    .body(BinaryData.fromBytes(new byte[64])).build());
        }
        GetObjectRequest request = gcmGetRequest().toBuilder().range("bytes=17-30").build();
        for (String error : Arrays.asList("status", "range", "length", "total", "metadata", "truncated")) {
            List<String> cleanup = new ArrayList<>();
            OSSClient transport = new StubOSSClient() {
                @Override
                public GetObjectResult getObject(GetObjectRequest adjusted, OperationOptions options) {
                    assertThat(adjusted.range()).isEqualTo("bytes=16-30");
                    GetObjectResult original = stubClient.getObject(adjusted, options);
                    Map<String, String> headers = original.headers();
                    GetObjectResult.Builder builder = original.toBuilder();
                    if (error.equals("status")) {
                        builder.statusCode(200);
                    } else if (error.equals("range")) {
                        headers.put("Content-Range", "bytes 17-30/80");
                    } else if (error.equals("length")) {
                        headers.put("Content-Length", "14");
                    } else if (error.equals("total")) {
                        headers.put("Content-Range", "bytes 16-30/81");
                    } else if (error.equals("metadata")) {
                        headers.remove(CryptoHeaders.X_OSS_META_CRYPTO_UNENCRYPTION_CONTENT_LENGTH);
                    }
                    return builder.innerBody(com.aliyun.sdk.service.oss2.transport.AbortableInputStream.create(
                            new ByteArrayInputStream(new byte[14]) {
                                @Override
                                public void close() {
                                    cleanup.add("close");
                                }
                            }, () -> cleanup.add("abort"))).build();
                }
            };
            try (OSSEncryptionClient client = gcmRangeClient(transport, ContentEncryptionAlgorithm.AES_GCM)) {
                if (error.equals("truncated")) {
                    try (GetObjectResult result = client.getObject(request)) {
                        assertThatThrownBy(() -> result.body().read()).isInstanceOf(EOFException.class);
                    }
                } else {
                    assertThatThrownBy(() -> client.getObject(request)).as(error).isInstanceOf(IllegalArgumentException.class);
                }
            }
            assertThat(cleanup).as(error).containsExactly("abort", "close");
        }
    }

    @Test
    void gcmRangeIsOptInAndRejectsUnsupportedRanges() throws Exception {
        MasterCipher master = testRsaMasterCipher();
        GetObjectRequest request = gcmGetRequest().toBuilder().range("bytes=1-").build();
        try (OSSEncryptionClient post = postDownloadGcmClient(master, ContentEncryptionAlgorithm.AES_GCM);
             OSSEncryptionClient optIn = gcmRangeClient(stubClient, ContentEncryptionAlgorithm.AES_GCM)) {
            assertThatThrownBy(() -> post.getObject(request)).isInstanceOf(UnsupportedOperationException.class);
            for (String invalid : Arrays.asList("bytes=-5", "bytes=0-1,3-4", "bytes=3-1", "bytes=3--1", "bytes=68719476704-")) {
                assertThatThrownBy(() -> optIn.getObject(request.toBuilder().range(invalid).build()))
                        .as(invalid).isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThatThrownBy(() -> EncryptionConfiguration.newBuilder().masterCipher(master)
                .algorithm(ContentEncryptionAlgorithm.AES_GCM).enableUnauthenticatedGcmRangeReads(true)
                .enablePostDownloadAuthentication(true).build()).isInstanceOf(IllegalArgumentException.class);
    }

    private OSSEncryptionClient gcmRangeClient(OSSClient inner, ContentEncryptionAlgorithm algorithm) {
        return new OSSEncryptionClient(inner, EncryptionConfiguration.newBuilder().masterCipher(testRsaMasterCipher())
                .algorithm(algorithm).enableUnauthenticatedGcmRangeReads(true).build());
    }

    private static OSSEncryptionClient syncGcmLocalClient(String endpoint, MasterCipher master, long limit,
                                                           HttpClient transport) {
        OSSClientBuilder builder = OSSClient.newBuilder().region("cn-hangzhou").endpoint(endpoint).usePathStyle(true)
                .credentialsProvider(new StaticCredentialsProvider("ak", "sk"));
        if (transport != null) {
            builder.httpClient(transport);
        }
        return new OSSEncryptionClient(builder.build(), EncryptionConfiguration.newBuilder()
                .algorithm(ContentEncryptionAlgorithm.AES_GCM).masterCipher(master).setBufferSize(limit)
                .enableUnauthenticatedGcmRangeReads(true).build());
    }

    @Test
    void syncGcmAbortsWhenActualBodyExceedsLimit() throws Exception {
        MasterCipher master = testRsaMasterCipher();
        try (OSSEncryptionClient writer = gcmClient(master)) {
            putGcmTestObject(writer);
        }
        int limit = stubClient.getStored("b", "gcm").body.length;
        ByteArrayInputStream body = new ByteArrayInputStream(new byte[limit + 2]);
        List<String> cleanup = new ArrayList<>();
        OSSClient transport = new StubOSSClient() {
            @Override
            public GetObjectResult getObject(GetObjectRequest request, OperationOptions options) {
                GetObjectResult raw = stubClient.getObject(request, options);
                return raw.toBuilder().innerBody(com.aliyun.sdk.service.oss2.transport.AbortableInputStream
                        .create(new FilterInputStream(body) {
                            @Override
                            public void close() throws IOException {
                                cleanup.add("close");
                                super.close();
                            }
                        }, () -> cleanup.add("abort"))).build();
            }
        };
        try (OSSEncryptionClient reader = new OSSEncryptionClient(transport, EncryptionConfiguration.newBuilder()
                .masterCipher(master).algorithm(ContentEncryptionAlgorithm.AES_GCM).setBufferSize(limit).build())) {
            assertThatThrownBy(() -> reader.getObject(gcmGetRequest())).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("exceeds its declared Content-Length");
            assertThat(body.available()).isEqualTo(1);
            assertThat(cleanup).containsExactly("abort", "close");
        }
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
    void postDownloadStreamsBeyondTheConfiguredBufferAndClosesTheBody() throws Exception {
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
        byte[] plaintext = new byte[3 * 8192 + 7];
        new Random(42).nextBytes(plaintext);
        try (OSSEncryptionClient client = postDownloadGcmClient(master, ContentEncryptionAlgorithm.AES_GCM)) {
            client.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                    .body(BinaryData.fromBytes(plaintext)).build());

            try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                assertThat(result.contentLength()).isEqualTo((long) plaintext.length);
                VerifiableInputStream body = (VerifiableInputStream) result.body();
                assertThat(bytesRead.get()).isZero();
                assertThat(body.read()).isEqualTo(plaintext[0] & 0xff);
                assertThat(bytesRead.get()).isPositive().isLessThan(plaintext.length);
                assertThat(readBytes(body)).isEqualTo(Arrays.copyOfRange(plaintext, 1, plaintext.length));
                body.verify();
            }
            assertThat(closes.get()).isEqualTo(1);

            StubOSSClient.StoredObject stored = stubClient.getStored("b", "gcm");
            stored.body[stored.body.length - 1] ^= 1;
            try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                VerifiableInputStream body = (VerifiableInputStream) result.body();
                assertThat(readBytes(body)).isEqualTo(plaintext);
                assertThatThrownBy(body::verify).isInstanceOf(IOException.class)
                        .hasMessageContaining("GCM authentication failed");
            }
            assertThat(closes.get()).isEqualTo(2);
            try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                assertThat(result.body().read()).isEqualTo(plaintext[0] & 0xff);
            }
            assertThat(closes.get()).isEqualTo(3);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ContentEncryptionAlgorithm.class, names = {"AES_GCM", "AES_GCM_WITH_KEY_COMMITMENT"})
    void postDownloadAuthenticatesEmptyObjects(ContentEncryptionAlgorithm algorithm) throws Exception {
        try (OSSEncryptionClient client = postDownloadGcmClient(testRsaMasterCipher(), algorithm)) {
            client.putObject(PutObjectRequest.newBuilder().bucket("b").key("gcm")
                    .body(BinaryData.fromBytes(new byte[0])).build());
            try (GetObjectResult result = client.getObject(gcmGetRequest())) {
                VerifiableInputStream body = (VerifiableInputStream) result.body();
                assertThat(body.read()).isEqualTo(-1);
                body.verify();
            }
        }
    }

    private OSSEncryptionClient postDownloadGcmClient(MasterCipher master, ContentEncryptionAlgorithm algorithm) {
        return new OSSEncryptionClient(stubClient, EncryptionConfiguration.newBuilder()
                .masterCipher(master).algorithm(algorithm)
                .setBufferSize(16).enablePostDownloadAuthentication(true).build());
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
        return gcmClient(masterCipher, ContentEncryptionAlgorithm.AES_GCM, downloadBufferSize);
    }

    private OSSEncryptionClient gcmClient(MasterCipher masterCipher, ContentEncryptionAlgorithm algorithm,
                                         long downloadBufferSize) {
        return new OSSEncryptionClient(stubClient, EncryptionConfiguration.newBuilder()
                .masterCipher(masterCipher).algorithm(algorithm)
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
            int status = 200;
            if (request.range() != null) {
                String range = request.range();
                if (range.startsWith("bytes=")) {
                    String rangeSpec = range.substring(6);
                    String[] parts = rangeSpec.split("-", 2);
                    int start = parts[0].isEmpty() ? 0 : Integer.parseInt(parts[0]);
                    int end = parts[1].isEmpty() ? body.length - 1
                            : (int) Math.min(body.length - 1, Long.parseLong(parts[1]));
                    body = Arrays.copyOfRange(body, start, end + 1);
                    respHeaders.put("Content-Length", String.valueOf(body.length));
                    respHeaders.put("Content-Range",
                            "bytes " + start + "-" + end + "/" + obj.body.length);
                    status = 206;
                }
            }

            return GetObjectResult.newBuilder()
                    .statusCode(status)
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
