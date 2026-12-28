package com.aliyun.sdk.service.oss2.paginator;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.credentials.AnonymousCredentialsProvider;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.retry.NopRetryer;
import com.aliyun.sdk.service.oss2.transport.*;
import com.aliyun.sdk.service.oss2.utils.HttpUtils;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class OSSListPaginatorTest {
    private static final String BUCKET = "page-bucket";
    private static final PaginatorOptions ONE_PER_PAGE = PaginatorOptions.newBuilder().limit(1L).build();

    @Test
    public void listObjectsAdvancesDecodedMarkerAndStopsOnUntruncatedPage() throws Exception {
        Pages transport = new Pages(
                xml("ListBucketResult", "<IsTruncated>true</IsTruncated><EncodingType>url</EncodingType>"
                        + "<NextMarker>p%2Fa%20%2B</NextMarker><Contents><Key>p%2Fa%20%2B</Key></Contents>"),
                xml("ListBucketResult", "<IsTruncated>false</IsTruncated><NextMarker>do-not-use</NextMarker>"
                        + "<Contents><Key>p/b</Key></Contents>"));
        ListObjectsRequest request = ListObjectsRequest.newBuilder().bucket(BUCKET)
                .prefix("p/").marker("p/start").maxKeys(10L).build();
        try (OSSClient client = client(transport)) {
            Iterator<ListObjectsResult> pages = client.listObjectsPaginator(request, ONE_PER_PAGE).iterator();
            assertThat(pages.hasNext()).isTrue();
            assertThat(pages.hasNext()).isTrue();
            assertThat(transport.requests).isEmpty();
            assertThat(pages.next().contents()).extracting(o -> o.key()).containsExactly("p/a +");
            assertThat(pages.hasNext()).isTrue();
            assertThat(pages.next().contents()).extracting(o -> o.key()).containsExactly("p/b");
            assertExhausted(pages, transport);

            assertThat(transport.query(0)).containsEntry("marker", "p/start");
            assertThat(transport.query(1)).containsEntry("marker", "p/a +");
            assertThat(transport.requests.get(1).uri().getRawQuery()).contains("marker=p%2Fa%20%2B");
            assertThat(request.marker()).isEqualTo("p/start");
            assertThat(request.maxKeys()).isEqualTo(10L);
            assertObjectQueries(transport);
        }
    }

    @Test
    public void listObjectsV2KeepsOpaqueTokenAndStartsEachIteratorFromOriginalRequest() throws Exception {
        String first = xml("ListBucketResult", "<IsTruncated>true</IsTruncated>"
                + "<NextContinuationToken>next+/=</NextContinuationToken><Contents><Key>p/a</Key></Contents>");
        Pages transport = new Pages(first,
                xml("ListBucketResult", "<Contents><Key>p/b</Key></Contents>"), first);
        try (OSSClient client = client(transport)) {
            ListObjectsV2Iterable iterable = client.listObjectsV2Paginator(ListObjectsV2Request.newBuilder()
                    .bucket(BUCKET).prefix("p/").startAfter("p/start").build(), ONE_PER_PAGE);
            Iterator<ListObjectsV2Result> pages = iterable.iterator();
            assertThat(pages.next().contents()).extracting(o -> o.key()).containsExactly("p/a");
            assertThat(pages.next().contents()).extracting(o -> o.key()).containsExactly("p/b");
            assertExhausted(pages, transport); // Missing IsTruncated also terminates the walk.
            assertThat(transport.query(0)).doesNotContainKey("continuation-token");
            assertThat(transport.query(1)).containsEntry("continuation-token", "next+/=");
            assertThat(transport.requests.get(1).uri().getRawQuery())
                    .contains("continuation-token=next%2B%2F%3D");
            assertThat(iterable.iterator().next().contents()).extracting(o -> o.key()).containsExactly("p/a");
            assertThat(transport.query(2)).isEqualTo(transport.query(0));
            assertObjectQueries(transport);
            for (int i = 0; i < 3; i++) {
                assertThat(transport.query(i)).containsEntry("list-type", "2").containsEntry("start-after", "p/start");
            }
        }
    }

    @Test
    public void listBucketsUsesNextMarkerAndReturnsFinalEmptyPage() throws Exception {
        Pages transport = new Pages(
                xml("ListAllMyBucketsResult", "<IsTruncated>true</IsTruncated><NextMarker>test-a</NextMarker>"
                        + "<Buckets><Bucket><Name>test-a</Name></Bucket></Buckets>"),
                xml("ListAllMyBucketsResult", "<IsTruncated>false</IsTruncated><Buckets/>"));
        try (OSSClient client = client(transport)) {
            Iterator<ListBucketsResult> pages = client.listBucketsPaginator(ListBucketsRequest.newBuilder()
                    .prefix("test-").maxKeys(5L).build()).iterator();
            assertThat(pages.next().buckets()).extracting(b -> b.name()).containsExactly("test-a");
            assertThat(pages.hasNext()).isTrue();
            assertThat(pages.next().buckets()).isEmpty();
            assertExhausted(pages, transport);
            assertThat(transport.query(0)).doesNotContainKey("marker");
            assertThat(transport.query(1)).containsEntry("marker", "test-a");
            for (int i = 0; i < 2; i++) {
                assertThat(transport.query(i)).containsEntry("prefix", "test-").containsEntry("max-keys", "5");
            }
        }
    }

    @Test
    public void listMultipartUploadsAdvancesBothMarkersForTheSameKey() throws Exception {
        Pages transport = new Pages(
                xml("ListMultipartUploadsResult", "<IsTruncated>true</IsTruncated>"
                        + "<NextKeyMarker>p/key</NextKeyMarker><NextUploadIdMarker>id+1</NextUploadIdMarker>"
                        + "<Upload><Key>p/key</Key><UploadId>id+1</UploadId></Upload>"),
                xml("ListMultipartUploadsResult", "<IsTruncated>false</IsTruncated>"
                        + "<Upload><Key>p/key</Key><UploadId>id+2</UploadId></Upload>"));
        try (OSSClient client = client(transport)) {
            Iterator<ListMultipartUploadsResult> pages = client.listMultipartUploadsPaginator(
                    ListMultipartUploadsRequest.newBuilder().bucket(BUCKET).prefix("p/")
                            .keyMarker("p/initial").uploadIdMarker("initial").maxUploads(9L)
                            .requestPayer("requester").build(), ONE_PER_PAGE).iterator();
            assertThat(pages.next().uploads()).extracting(u -> u.uploadId()).containsExactly("id+1");
            assertThat(pages.next().uploads()).extracting(u -> u.uploadId()).containsExactly("id+2");
            assertExhausted(pages, transport);
            assertThat(transport.query(0)).containsEntry("key-marker", "p/initial").containsEntry("upload-id-marker", "initial");
            assertThat(transport.query(1)).containsEntry("key-marker", "p/key").containsEntry("upload-id-marker", "id+1");
            for (int i = 0; i < 2; i++) {
                assertThat(transport.query(i)).containsEntry("uploads", "")
                        .containsEntry("prefix", "p/").containsEntry("max-uploads", "1");
                assertThat(transport.requests.get(i).headers()).containsEntry("x-oss-request-payer", "requester");
            }
        }
    }

    @Test
    public void listPartsUsesNumericMarkerWithoutChangingUploadId() throws Exception {
        Pages transport = new Pages(
                xml("ListPartsResult", "<IsTruncated>true</IsTruncated><NextPartNumberMarker>3</NextPartNumberMarker>"
                        + "<Part><PartNumber>3</PartNumber></Part>"),
                xml("ListPartsResult", "<IsTruncated>false</IsTruncated><Part><PartNumber>8</PartNumber></Part>"));
        try (OSSClient client = client(transport)) {
            Iterator<ListPartsResult> pages = client.listPartsPaginator(ListPartsRequest.newBuilder().bucket(BUCKET)
                    .key("p/key").uploadId("id+/=").partNumberMarker(2L).build(), ONE_PER_PAGE).iterator();
            assertThat(pages.next().parts()).extracting(p -> p.partNumber()).containsExactly(3L);
            assertThat(pages.next().parts()).extracting(p -> p.partNumber()).containsExactly(8L);
            assertExhausted(pages, transport);
            assertThat(transport.query(0)).containsEntry("part-number-marker", "2");
            assertThat(transport.query(1)).containsEntry("part-number-marker", "3");
            for (int i = 0; i < 2; i++) {
                assertThat(transport.query(i)).containsEntry("uploadId", "id+/=").containsEntry("max-parts", "1");
                assertThat(transport.requests.get(i).uri().getPath()).isEqualTo("/p/key");
            }
        }
    }

    @Test
    public void listObjectVersionsAdvancesVersionAndKeyMarkers() throws Exception {
        Pages transport = new Pages(
                xml("ListVersionsResult", "<IsTruncated>true</IsTruncated><NextKeyMarker>p/key</NextKeyMarker>"
                        + "<NextVersionIdMarker>v+1</NextVersionIdMarker><Version><Key>p/key</Key><VersionId>v+1</VersionId></Version>"),
                xml("ListVersionsResult", "<IsTruncated>false</IsTruncated>"
                        + "<Version><Key>p/key</Key><VersionId>v+2</VersionId></Version>"));
        try (OSSClient client = client(transport)) {
            Iterator<ListObjectVersionsResult> pages = client.listObjectVersionsPaginator(ListObjectVersionsRequest.newBuilder()
                    .bucket(BUCKET).prefix("p/").build(), ONE_PER_PAGE).iterator();
            assertThat(pages.next().versions()).extracting(v -> v.versionId()).containsExactly("v+1");
            assertThat(pages.next().versions()).extracting(v -> v.versionId()).containsExactly("v+2");
            assertExhausted(pages, transport);
            assertThat(transport.query(0)).doesNotContainKeys("key-marker", "version-id-marker");
            assertThat(transport.query(1)).containsEntry("key-marker", "p/key").containsEntry("version-id-marker", "v+1");
            assertObjectQueries(transport);
        }
    }

    private static String xml(String root, String body) {
        return "<" + root + ">" + body + "</" + root + ">";
    }

    private static OSSClient client(Pages transport) {
        return OSSClient.newBuilder().region("cn-hangzhou").endpoint("https://oss.example.invalid")
                .credentialsProvider(new AnonymousCredentialsProvider()).retryer(new NopRetryer())
                .httpClient(transport).build();
    }

    private static void assertExhausted(Iterator<?> pages, Pages transport) {
        assertThat(pages.hasNext()).isFalse();
        assertThatThrownBy(pages::next).isInstanceOf(NoSuchElementException.class);
        assertThat(transport.requests).hasSize(2);
    }

    private static void assertObjectQueries(Pages transport) {
        for (int i = 0; i < transport.requests.size(); i++) {
            assertThat(transport.query(i)).containsEntry("prefix", "p/").containsEntry("max-keys", "1");
            assertThat(transport.requests.get(i).uri().getHost()).isEqualTo(BUCKET + ".oss.example.invalid");
        }
    }

    private static final class Pages implements HttpClient {
        private final Queue<String> responses;
        private final List<RequestMessage> requests = new ArrayList<>();

        private Pages(String... responses) {
            this.responses = new ArrayDeque<>(Arrays.asList(responses));
        }

        @Override
        public ResponseMessage send(RequestMessage request, RequestContext context) {
            requests.add(request);
            assertThat(request.method()).isEqualTo("GET");
            assertThat(responses).as("scripted page for %s", request.uri()).isNotEmpty();
            return ResponseMessage.newBuilder().request(request).statusCode(200)
                    .body(new StringBinaryData(responses.remove())).build();
        }

        private Map<String, String> query(int requestIndex) {
            return HttpUtils.uriParams(requests.get(requestIndex).uri());
        }
    }
}