package com.aliyun.sdk.service.oss2.transport;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.credentials.StaticCredentialsProvider;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectResult;
import com.aliyun.sdk.service.oss2.retry.NopRetryer;
import com.aliyun.sdk.service.oss2.transport.apache5client.Apache5HttpClient;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * abort() drops the connection, close() reads the body to the end.
 */
public class Apache5HttpClientAbortTest {

    @Test
    public void abortDropsTheConnectionWithoutReadingTheRest() throws Exception {
        try (Apache5HttpClient client = Apache5HttpClient.custom().build();
             AbortTestFixture server = new AbortTestFixture()) {

            AbortableInputStream body = open(server, client);
            body.abort();
            server.awaitQuiet(5000);

            assertNotFullyDownloaded(server);

            // close() after abort() stays quiet
            body.close();
        }
    }

    @Test
    public void closeReadsToTheEndSoTheConnectionIsReusable() throws Exception {
        try (Apache5HttpClient client = Apache5HttpClient.custom().build();
             AbortTestFixture server = new AbortTestFixture()) {

            InputStream body = open(server, client);
            body.close();
            server.awaitDone(10000);

            assertNull(String.valueOf(server.failure()), server.failure());
            assertEquals("close() should still read the object to the end",
                    AbortTestFixture.TOTAL, server.written());
        }
    }

    @Test
    public void abortReleasesTheConnectionForTheNextRequest() throws Exception {
        try (Apache5HttpClient client = Apache5HttpClient.custom()
                .maxConnections(1)
                .connectionRequestTimeout(5000)
                .build();
             AbortTestFixture server = new AbortTestFixture()) {

            AbortableInputStream body = open(server, client);
            body.abort();
            body.close();

            InputStream next = open(server, client);
            assertEquals(2, server.requests());
            next.close();
        }
    }

    @Test
    public void abortBeforeTheFirstReadDropsTheConnection() throws Exception {
        try (Apache5HttpClient client = Apache5HttpClient.custom().build();
             AbortTestFixture server = new AbortTestFixture()) {

            ResponseMessage response = server.send(client);
            assertEquals(200, response.statusCode());
            InputStream body = response.body().toStream();

            ((AbortableInputStream) body).abort();
            server.awaitQuiet(5000);

            assertNotFullyDownloaded(server);
            body.close();
        }
    }

    @Test
    public void abortIsIdempotent() throws Exception {
        try (Apache5HttpClient client = Apache5HttpClient.custom().build();
             AbortTestFixture server = new AbortTestFixture()) {

            AbortableInputStream body = open(server, client);
            body.abort();
            body.abort();
            server.awaitQuiet(5000);

            assertNotFullyDownloaded(server);
            body.close();
        }
    }

    @Test
    public void abortAfterReadingTheWholeBodyKeepsTheClientUsable() throws Exception {
        try (Apache5HttpClient client = Apache5HttpClient.custom().build();
             AbortTestFixture server = new AbortTestFixture()) {

            AbortableInputStream body = open(server, client);
            byte[] buffer = new byte[64 * 1024];
            while (body.read(buffer) != -1) {
                // read to the end
            }
            assertEquals(AbortTestFixture.TOTAL, server.written());
            body.close();
            body.abort();

            InputStream next = open(server, client);
            assertEquals(2, server.requests());
            next.close();
        }
    }

    @Test
    public void getObjectResultAbortDropsTheConnection() throws Exception {
        try (AbortTestFixture server = new AbortTestFixture();
             OSSClient client = OSSClient.newBuilder()
                     .region("cn-hangzhou")
                     .endpoint(server.uri())
                     .credentialsProvider(new StaticCredentialsProvider("ak", "sk"))
                     .retryer(new NopRetryer())
                     .httpClient(Apache5HttpClient.custom().build())
                     .build()) {

            GetObjectResult result = client.getObject(GetObjectRequest.newBuilder()
                    .bucket("bucket")
                    .key("key")
                    .build());
            assertEquals(200, result.statusCode());

            InputStream body = result.body();
            assertTrue("the body of the result must stay abortable, was " + body.getClass(),
                    body instanceof AbortableInputStream);
            server.readHead(body);

            result.abort();
            server.awaitQuiet(5000);
            assertNotFullyDownloaded(server);

            result.close();
        }
    }

    /**
     * Starts streaming a response and reads its first bytes.
     */
    private static AbortableInputStream open(AbortTestFixture server, HttpClient client) throws IOException {
        ResponseMessage response = server.send(client);
        assertEquals(200, response.statusCode());
        assertNull("the body must be streamed, not buffered", response.body().getLength());

        InputStream body = response.body().toStream();
        assertTrue("the streaming path must hand out an AbortableInputStream",
                body instanceof AbortableInputStream);
        server.readHead(body);
        return (AbortableInputStream) body;
    }

    private static void assertNotFullyDownloaded(AbortTestFixture server) {
        assertTrue("abort() downloaded the object, " + server.written() + " of "
                + AbortTestFixture.TOTAL + " bytes", server.written() < AbortTestFixture.TOTAL);
    }
}
