package com.aliyun.sdk.service.oss2;

import com.aliyun.sdk.service.oss2.credentials.AnonymousCredentialsProvider;
import com.aliyun.sdk.service.oss2.credentials.StaticCredentialsProvider;
import com.aliyun.sdk.service.oss2.exceptions.CredentialsException;
import com.aliyun.sdk.service.oss2.exceptions.PresignExpirationException;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.transport.HttpClient;
import com.aliyun.sdk.service.oss2.utils.HttpUtils;
import org.junit.Test;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

public class OSSPresignerTest {
    private static final String BUCKET = "presign-bucket";
    private static final String KEY = "folder/a +雪.txt";
    private static final String UPLOAD = "upload+/=";
    private static final DateTimeFormatter SIGNING_DATE = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'");

    @Test
    public void getObjectV4SignsResponseOverridesAndSelectedHeaders() throws Exception {
        Instant expiration = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1200);
        try (OSSClient client = clientBuilder().additionalHeaders(Arrays.asList("Range", "missing-header")).build()) {
            PresignResult result = client.presign(GetObjectRequest.newBuilder().bucket(BUCKET).key(KEY)
                            .range("bytes=1-5").ifMatch("\"unsigned-if-match\"")
                            .responseContentDisposition("attachment; filename=\"a +.txt\"")
                            .versionId("version+/=").requestPayer("requester").build(),
                    PresignOptions.newBuilder().expiration(expiration).build());
            Map<String, String> query = assertV4(result, "GET");
            assertThat(query).containsEntry("response-content-disposition", "attachment; filename=\"a +.txt\"")
                    .containsEntry("versionId", "version+/=").containsEntry("x-oss-additional-headers", "range");
            assertThat(result.signedHeaders().get()).containsOnly(
                    entry("Range", "bytes=1-5"), entry("x-oss-request-payer", "requester"));
            assertThat(result.expiration()).contains(expiration);
            Instant signedAt = LocalDateTime.parse(query.get("x-oss-date"), SIGNING_DATE).toInstant(ZoneOffset.UTC);
            assertThat(signedAt.plusSeconds(Long.parseLong(query.get("x-oss-expires"))))
                    .isBetween(expiration.minusSeconds(1), expiration);
        }
    }

    @Test
    public void putObjectV1SignsContentTypeMetadataAndSessionToken() throws Exception {
        Instant expiration = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(900);
        try (OSSClient client = clientBuilder().signatureVersion("v1").build()) {
            PresignResult result = client.presign(PutObjectRequest.newBuilder().bucket(BUCKET).key(KEY)
                            .contentType("text/plain").metadata(Collections.singletonMap("origin", "test")).build(),
                    PresignOptions.newBuilder().expiration(expiration).build());
            Map<String, String> query = HttpUtils.uriParams(assertObjectUrl(result, "PUT"));
            assertThat(query).containsEntry("OSSAccessKeyId", "ak").containsEntry("security-token", "token+/=")
                    .containsEntry("Expires", Long.toString(expiration.getEpochSecond()))
                    .doesNotContainKey("x-oss-signature-version");
            assertThat(query.get("Signature")).isNotBlank();
            assertThat(result.signedHeaders().get()).containsOnly(
                    entry("Content-Type", "text/plain"), entry("x-oss-meta-origin", "test"));
            assertThat(result.expiration()).contains(expiration);
        }
    }

    @Test
    public void headObjectUsesDefaultExpiryAndDoesNotSignUnselectedConditions() throws Exception {
        try (OSSClient client = clientBuilder().build()) {
            PresignResult result = client.presign(HeadObjectRequest.newBuilder().bucket(BUCKET).key(KEY)
                    .versionId("v2").ifMatch("\"etag\"").build());
            Map<String, String> query = assertV4(result, "HEAD");
            assertThat(query).containsEntry("versionId", "v2").doesNotContainKey("x-oss-additional-headers");
            assertThat(Long.parseLong(query.get("x-oss-expires"))).isBetween(899L, 900L);
            assertThat(result.signedHeaders().get()).isEmpty();
        }
    }

    @Test
    public void initiateMultipartUploadSignsUploadsSubresourceAndHeaders() throws Exception {
        try (OSSClient client = clientBuilder().build()) {
            PresignResult result = client.presign(InitiateMultipartUploadRequest.newBuilder().bucket(BUCKET).key(KEY)
                    .encodingType("url").contentType("application/octet-stream").build());
            assertThat(assertV4(result, "POST")).containsEntry("uploads", "").containsEntry("encoding-type", "url")
                    .doesNotContainKey("uploadId");
            assertThat(result.signedHeaders().get()).containsOnly(entry("Content-Type", "application/octet-stream"));
        }
    }

    @Test
    public void uploadPartSignsPartNumberAndContentMd5() throws Exception {
        try (OSSClient client = clientBuilder().build()) {
            PresignResult result = client.presign(UploadPartRequest.newBuilder().bucket(BUCKET).key(KEY)
                    .uploadId(UPLOAD).partNumber(7L).contentMD5("1B2M2Y8AsgTpgAmY7PhCfg==").build());
            assertThat(assertV4(result, "PUT")).containsEntry("uploadId", UPLOAD).containsEntry("partNumber", "7");
            assertThat(result.signedHeaders().get()).containsOnly(entry("Content-MD5", "1B2M2Y8AsgTpgAmY7PhCfg=="));
        }
    }

    @Test
    public void completeAndAbortMultipartUploadSignDifferentMethodsForSameUpload() throws Exception {
        PresignOptions options = PresignOptions.newBuilder().expiration(Duration.ofMinutes(3)).build();
        try (OSSClient client = clientBuilder().build()) {
            PresignResult complete = client.presign(CompleteMultipartUploadRequest.newBuilder().bucket(BUCKET).key(KEY)
                    .uploadId(UPLOAD).encodingType("url").build(), options);
            assertThat(assertV4(complete, "POST")).containsEntry("uploadId", UPLOAD).containsEntry("encoding-type", "url")
                    .doesNotContainKeys("uploads", "partNumber");
            PresignResult abort = client.presign(AbortMultipartUploadRequest.newBuilder().bucket(BUCKET).key(KEY)
                    .uploadId(UPLOAD).requestPayer("requester").build(), options);
            assertThat(assertV4(abort, "DELETE")).containsEntry("uploadId", UPLOAD)
                    .doesNotContainKeys("uploads", "partNumber", "encoding-type");
            assertThat(abort.signedHeaders().get()).containsOnly(entry("x-oss-request-payer", "requester"));
            assertThat(complete.expiration()).isEqualTo(options.expiration());
            assertThat(abort.expiration()).isEqualTo(options.expiration());
        }
    }

    @Test
    public void rejectsMissingOperationFieldsBeforeSigning() throws Exception {
        try (OSSClient client = clientBuilder().build()) {
            assertThatThrownBy(() -> client.presign(PutObjectRequest.newBuilder().key(KEY).build()))
                    .isInstanceOf(NullPointerException.class).hasMessage("request.bucket is required");
            assertThatThrownBy(() -> client.presign(HeadObjectRequest.newBuilder().bucket(BUCKET).build()))
                    .isInstanceOf(NullPointerException.class).hasMessage("request.key is required");
            assertThatThrownBy(() -> client.presign(UploadPartRequest.newBuilder().bucket(BUCKET).key(KEY)
                    .uploadId(UPLOAD).build()))
                    .isInstanceOf(NullPointerException.class).hasMessage("request.partNumber is required");
            assertThatThrownBy(() -> client.presign(CompleteMultipartUploadRequest.newBuilder().bucket(BUCKET).key(KEY).build()))
                    .isInstanceOf(NullPointerException.class).hasMessage("request.uploadId is required");
            assertThatThrownBy(() -> client.presign(AbortMultipartUploadRequest.newBuilder().bucket(BUCKET).key(KEY).build()))
                    .isInstanceOf(NullPointerException.class).hasMessage("request.uploadId is required");
        }
    }

    @Test
    public void rejectsExcessiveV4ExpirationAndUnavailableCredentials() throws Exception {
        GetObjectRequest request = GetObjectRequest.newBuilder().bucket(BUCKET).key(KEY).build();
        try (OSSClient client = clientBuilder().build()) {
            assertThatThrownBy(() -> client.presign(request,
                    PresignOptions.newBuilder().expiration(Duration.ofDays(8)).build()))
                    .isInstanceOf(PresignExpirationException.class);
        }
        try (OSSClient client = clientBuilder().credentialsProvider(() -> null).build()) {
            assertThatThrownBy(() -> client.presign(request)).isInstanceOf(CredentialsException.class);
        }
    }

    @Test
    public void anonymousPresignKeepsOperationQueryWithoutSignatureOrExpiration() throws Exception {
        try (OSSClient client = clientBuilder().credentialsProvider(new AnonymousCredentialsProvider()).build()) {
            PresignResult result = client.presign(GetObjectRequest.newBuilder().bucket(BUCKET).key(KEY)
                    .versionId("public-ver").build(), null);
            assertThat(HttpUtils.uriParams(assertObjectUrl(result, "GET"))).containsOnly(entry("versionId", "public-ver"));
            assertThat(result.signedHeaders()).isEmpty();
            assertThat(result.expiration()).isEmpty();
        }
    }

    private static OSSClientBuilder clientBuilder() {
        // The fake transport has no send implementation: presigning must never perform I/O.
        return OSSClient.newBuilder().region("cn-hangzhou").endpoint("https://oss.example.invalid")
                .credentialsProvider(new StaticCredentialsProvider("ak", "sk", "token+/=")).httpClient(new HttpClient() {});
    }

    private static URI assertObjectUrl(PresignResult result, String method) {
        assertThat(result.method()).isEqualTo(method);
        URI uri = URI.create(result.url());
        assertThat(uri.getScheme()).isEqualTo("https");
        assertThat(uri.getHost()).isEqualTo(BUCKET + ".oss.example.invalid");
        assertThat(uri.getRawPath()).isEqualTo("/folder/a%20%2B%E9%9B%AA.txt");
        return uri;
    }

    private static Map<String, String> assertV4(PresignResult result, String method) {
        Map<String, String> query = HttpUtils.uriParams(assertObjectUrl(result, method));
        assertThat(query).containsEntry("x-oss-signature-version", "OSS4-HMAC-SHA256")
                .containsEntry("x-oss-security-token", "token+/=").containsKeys("x-oss-date", "x-oss-expires");
        assertThat(query.get("x-oss-date")).matches("\\d{8}T\\d{6}Z");
        assertThat(query.get("x-oss-credential"))
                .isEqualTo("ak/" + query.get("x-oss-date").substring(0, 8) + "/cn-hangzhou/oss/aliyun_v4_request");
        assertThat(query.get("x-oss-signature")).matches("[0-9a-f]{64}");
        return query;
    }
}
