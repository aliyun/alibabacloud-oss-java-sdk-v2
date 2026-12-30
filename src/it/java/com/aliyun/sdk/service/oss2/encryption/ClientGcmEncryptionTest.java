package com.aliyun.sdk.service.oss2.encryption;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.TestBase;
import com.aliyun.sdk.service.oss2.credentials.StaticCredentialsProvider;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import com.aliyun.sdk.service.oss2.utils.IOUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Uses a dedicated OSS test bucket or a temporary bucket created by the test framework. Does not require KMS. */
public class ClientGcmEncryptionTest {
    private static final String CEK_ALGORITHM = "client-side-encryption-cek-alg";
    private static final String FORMAT = "client-side-encryption-format";
    private static final String TAG = "client-side-encryption-tag";
    private static final int TAG_LENGTH = 16;

    private String bucket;
    private boolean createdBucket;
    private OSSEncryptionClient client;

    @BeforeEach
    void setUp() throws Exception {
        bucket = System.getenv("OSS_TEST_GCM_BUCKET");
        assumeTrue(present(TestBase.region()) && present(TestBase.accessKeyId()) && present(TestBase.accessKeySecret()),
                "需要配置 OSS 测试地域和凭据");

        client = encryptionClient(ContentEncryptionAlgorithm.AES_GCM);
        if (!present(bucket)) {
            bucket = TestBase.genBucketNamePrefix() + "-gcm";
            TestBase.createBucket(bucket);
            createdBucket = true;
        }
    }

    private static OSSEncryptionClient encryptionClient(ContentEncryptionAlgorithm algorithm) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        EncryptionConfiguration encryption = EncryptionConfiguration.newBuilder()
                .algorithm(algorithm)
                .masterCipher(OaepRsaMasterCipher.ofSha256(generator.generateKeyPair(), null))
                .build();
        OSSClientBuilder builder = OSSClient.newBuilder().region(TestBase.region())
                .credentialsProvider(new StaticCredentialsProvider(TestBase.accessKeyId(), TestBase.accessKeySecret()));
        if (present(TestBase.endpoint())) {
            builder.endpoint(TestBase.endpoint());
        }
        return new OSSEncryptionClient(builder.build(), encryption);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (client != null) {
            try (OSSEncryptionClient ignored = client) {
                if (createdBucket) {
                    TestBase.cleanBucket(bucket, TestBase.region());
                }
            }
        }
    }

    @Test
    void streamingPutAndAuthenticatedGetIncludingEmptyObject() throws Exception {
        for (int size : new int[]{0, 8193}) {
            String key = newKey();
            byte[] plaintext = data(size);
            try {
                putEncrypted(key, plaintext);
                assertTailFormat(key, size);
                assertPlaintext(key, plaintext);
            } finally {
                delete(key);
            }
        }
    }

    @Test
    void rejectsDraftMetadataTagAndTamperedTailTag() throws Exception {
        String key = newKey();
        String copy = newKey();
        byte[] plaintext = data(31);
        try {
            putEncrypted(key, plaintext);
            HeadObjectResult head = assertTailFormat(key, plaintext.length);
            byte[] wire = read(client.unwrap().getObject(getRequest(key)));
            assertThat(wire).hasSize(plaintext.length + TAG_LENGTH);
            Map<String, String> draft = new HashMap<>(head.metadata());
            draft.put(CEK_ALGORITHM, "AES/GCM/NoPadding");
            draft.put(TAG, Base64.getEncoder().encodeToString(Arrays.copyOfRange(wire, plaintext.length, wire.length)));
            putRaw(copy, Arrays.copyOf(wire, plaintext.length), draft);
            assertThatThrownBy(() -> client.getObject(getRequest(copy)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unsupported GCM envelope metadata");

            wire[wire.length - 1] ^= 1;
            putRaw(copy, wire, head.metadata());
            assertThatThrownBy(() -> client.getObject(getRequest(copy)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("GCM authentication failed");
        } finally {
            try {
                delete(copy);
            } finally {
                delete(key);
            }
        }
    }

    @Test
    void sequentialMultipartUploadsOneTailTagAndValidatesCompletionReceipts() throws Exception {
        String key = newKey();
        int partSize = 100 * 1024;
        byte[] plaintext = data(partSize + 17);
        try {
            InitiateMultipartUploadResult upload = client.initiateMultipartUpload(InitiateMultipartUploadRequest.newBuilder()
                    .bucket(bucket).key(key).csePartSize((long) partSize).cseDataSize((long) plaintext.length).build());
            String id = upload.initiateMultipartUpload().uploadId();
            CompleteMultipartUploadRequest completion;
            try {
                UploadPartRequest first = part(key, id, 1, plaintext, 0, partSize);
                UploadPartRequest last = part(key, id, 2, plaintext, partSize, plaintext.length - partSize);
                assertThatThrownBy(() -> client.uploadPart(upload.cseContext(), last)).hasMessageContaining("in order");
                Part one = receipt(1, client.uploadPart(upload.cseContext(), first).eTag());
                Part two = receipt(2, client.uploadPart(upload.cseContext(), last).eTag());
                ListPartsResult parts = client.listParts(ListPartsRequest.newBuilder()
                        .bucket(bucket).key(key).uploadId(id).build());
                assertThat(parts.parts()).extracting(Part::size).containsExactly((long) partSize, 17L + TAG_LENGTH);
                assertThatThrownBy(() -> client.completeMultipartUpload(complete(key, id, one, receipt(2, "wrong"))))
                        .hasMessageContaining("does not match");
                completion = complete(key, id, one, two);
            } catch (Exception | AssertionError failure) {
                try {
                    client.abortMultipartUpload(AbortMultipartUploadRequest.newBuilder()
                            .bucket(bucket).key(key).uploadId(id).build());
                } catch (RuntimeException abortFailure) {
                    failure.addSuppressed(abortFailure);
                }
                throw failure;
            }
            assertThat(client.completeMultipartUpload(completion).statusCode()).isEqualTo(200);
            assertTailFormat(key, plaintext.length);
            assertPlaintext(key, plaintext);
        } finally {
            delete(key);
        }
    }

    @Test
    void commitmentStartMetadataRoundTripsAndIsProtectedOnCopy() throws Exception {
        client.close();
        client = encryptionClient(ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT);
        String source = newKey();
        String copy = newKey();
        String startKey = "client-side-encryption-start";
        try {
            putEncrypted(source, data(17));
            String start = assertCommitmentFormat(source, 17);
            assertPlaintext(source, data(17));
            client.unwrap().copyObject(CopyObjectRequest.newBuilder().bucket(bucket).key(copy)
                    .sourceBucket(bucket).sourceKey(source).build());
            HeadObjectRequest head = HeadObjectRequest.newBuilder().bucket(bucket).key(copy).build();
            assertThat(client.unwrap().headObject(head).metadata()).containsEntry(startKey, start);
            String[] fields = start.split(",", -1);
            try {
                client.unwrap().copyObject(CopyObjectRequest.newBuilder().bucket(bucket).key(copy)
                        .sourceBucket(bucket).sourceKey(source).metadataDirective("REPLACE")
                        .metadata(java.util.Collections.singletonMap(startKey, fields[1] + "," + fields[0])).build());
            } catch (com.aliyun.sdk.service.oss2.exceptions.OperationException rejected) {
                assertThat(rejected.getCause()).isInstanceOf(com.aliyun.sdk.service.oss2.exceptions.ServiceException.class);
                assertThat(((com.aliyun.sdk.service.oss2.exceptions.ServiceException) rejected.getCause()).errorCode())
                        .isEqualTo("InvalidEncryptionRequest");
            }
            assertThat(client.unwrap().headObject(head).metadata()).containsEntry(startKey, start);

            assertPlaintext(copy, data(17));

            int partSize = 100 * 1024;
            byte[] plaintext = data(partSize + 17);
            InitiateMultipartUploadResult upload = client.initiateMultipartUpload(InitiateMultipartUploadRequest.newBuilder()
                    .bucket(bucket).key(source).csePartSize((long) partSize).cseDataSize((long) plaintext.length).build());
            String id = upload.initiateMultipartUpload().uploadId();
            boolean completed = false;
            try {
                Part first = receipt(1, client.uploadPart(upload.cseContext(), part(source, id, 1, plaintext, 0, partSize)).eTag());
                Part last = receipt(2, client.uploadPart(upload.cseContext(), part(source, id, 2, plaintext, partSize, 17)).eTag());
                client.completeMultipartUpload(complete(source, id, first, last));
                completed = true;
            } finally {
                if (!completed) {
                    client.abortMultipartUpload(AbortMultipartUploadRequest.newBuilder()
                            .bucket(bucket).key(source).uploadId(id).build());
                }
            }
            assertThat(assertCommitmentFormat(source, plaintext.length)).isNotEqualTo(start);
            assertPlaintext(source, plaintext);
        } finally {
            try {
                delete(copy);
            } finally {
                delete(source);
            }
        }
    }

    private String assertCommitmentFormat(String key, int plaintextLength) throws Exception {
        HeadObjectResult head = client.unwrap().headObject(HeadObjectRequest.newBuilder().bucket(bucket).key(key).build());
        assertThat(head.contentLength()).isEqualTo(plaintextLength + TAG_LENGTH);
        assertThat(head.metadata()).containsEntry(CEK_ALGORITHM, "AES-256-GCM-HKDF-SHA512-COMMIT-KEY,gcm-commit-v2")
                .doesNotContainKeys(FORMAT, TAG, "client-side-encryption-message-id", "client-side-encryption-key-commitment");
        String startKey = "client-side-encryption-start";
        String start = head.metadata().get(startKey);
        assertThat(start).isNotNull();
        String[] fields = start.split(",", -1);
        assertThat(fields).hasSize(2);
        for (String field : fields) {
            assertThat(Base64.getDecoder().decode(field)).hasSize(28);
        }
        try (GetObjectResult raw = client.unwrap().getObject(getRequest(key))) {
            assertThat(raw.metadata()).containsEntry(startKey, start);
        }
        return start;
    }

    private void putEncrypted(String key, byte[] plaintext) {
        assertThat(client.putObject(PutObjectRequest.newBuilder().bucket(bucket).key(key)
                .body(BinaryData.fromStream(new ByteArrayInputStream(plaintext), (long) plaintext.length))
                .build()).statusCode()).isEqualTo(200);
    }

    private void putRaw(String key, byte[] wire, Map<String, String> metadata) {
        client.unwrap().putObject(PutObjectRequest.newBuilder().bucket(bucket).key(key)
                .metadata(metadata).body(BinaryData.fromBytes(wire)).build());
    }

    private HeadObjectResult assertTailFormat(String key, long plainLength) {
        HeadObjectResult head = client.unwrap().headObject(HeadObjectRequest.newBuilder().bucket(bucket).key(key).build());
        assertThat(head.contentLength()).isEqualTo(plainLength + TAG_LENGTH);
        assertThat(head.metadata()).containsEntry(CEK_ALGORITHM, "AES/GCM/NoPadding,gcm-tail-v1")
                .containsEntry("client-side-encryption-wrap-alg", OaepRsaMasterCipher.WRAP_ALGORITHM_SHA256)
                .doesNotContainKeys(FORMAT, TAG);
        return head;
    }

    private void assertPlaintext(String key, byte[] plaintext) throws Exception {
        GetObjectResult result = client.getObject(getRequest(key));
        assertThat(result.contentLength()).isEqualTo((long) plaintext.length);
        assertThat(read(result)).isEqualTo(plaintext);
    }

    private GetObjectRequest getRequest(String key) {
        return GetObjectRequest.newBuilder().bucket(bucket).key(key).build();
    }

    private UploadPartRequest part(String key, String id, long number, byte[] data, int offset, int length) {
        return UploadPartRequest.newBuilder().bucket(bucket).key(key).uploadId(id).partNumber(number)
                .body(BinaryData.fromStream(new ByteArrayInputStream(data, offset, length), (long) length)).build();
    }

    private CompleteMultipartUploadRequest complete(String key, String id, Part... parts) {
        return CompleteMultipartUploadRequest.newBuilder().bucket(bucket).key(key).uploadId(id)
                .completeMultipartUpload(CompleteMultipartUpload.newBuilder().parts(Arrays.asList(parts)).build()).build();
    }

    private void delete(String key) {
        client.unwrap().deleteObject(DeleteObjectRequest.newBuilder().bucket(bucket).key(key).build());
    }

    private static byte[] read(GetObjectResult result) throws Exception {
        try (InputStream stream = result.body()) {
            return IOUtils.toByteArray(stream);
        }
    }

    private static Part receipt(long partNumber, String etag) {
        return Part.newBuilder().partNumber(partNumber).eTag(etag).build();
    }

    private static String newKey() {
        return "sdk-java-it/gcm/" + UUID.randomUUID();
    }

    private static byte[] data(int size) {
        byte[] data = new byte[size];
        new Random(size).nextBytes(data);
        return data;
    }

    private static boolean present(String value) {
        return value != null && !value.trim().isEmpty();
    }
}