package com.aliyun.sdk.service.oss2.transport;

import com.aliyun.sdk.service.oss2.transport.apache4client.Apache4HttpClient;
import org.junit.Test;

import java.io.InputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The Apache 4 transport keeps the same abort() and close() behaviour as the Apache 5 one.
 */
public class Apache4HttpClientAbortTest {

    @Test
    public void abortDropsTheConnectionWithoutReadingTheRest() throws Exception {
        try (Apache4HttpClient client = Apache4HttpClient.custom().build();
             AbortTestFixture server = new AbortTestFixture()) {

            ResponseMessage response = server.send(client);
            assertEquals(200, response.statusCode());
            InputStream body = response.body().toStream();
            assertTrue("the streaming path must hand out an AbortableInputStream",
                    body instanceof AbortableInputStream);
            server.readHead(body);

            ((AbortableInputStream) body).abort();
            server.awaitQuiet(5000);

            assertTrue("abort() downloaded the object, " + server.written() + " of "
                    + AbortTestFixture.TOTAL + " bytes", server.written() < AbortTestFixture.TOTAL);

            // close() after abort() stays quiet
            body.close();
        }
    }

    @Test
    public void closeReadsToTheEndSoTheConnectionIsReusable() throws Exception {
        try (Apache4HttpClient client = Apache4HttpClient.custom().build();
             AbortTestFixture server = new AbortTestFixture()) {

            ResponseMessage response = server.send(client);
            InputStream body = response.body().toStream();
            server.readHead(body);

            body.close();
            server.awaitDone(10000);

            assertNull(String.valueOf(server.failure()), server.failure());
            assertEquals("close() should still read the object to the end",
                    AbortTestFixture.TOTAL, server.written());
        }
    }
}
