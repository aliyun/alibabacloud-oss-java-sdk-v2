package com.aliyun.sdk.service.oss2.transport;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertTrue;

/**
 * A loopback HTTP server that answers every request with a {@link #TOTAL} byte body.
 * <p>
 * Requests are served one after another, on a fresh or a kept-alive connection. The counters
 * describe the request being served: they are reset when the next request arrives.
 */
final class AbortTestFixture implements AutoCloseable {

    /**
     * Size of the body of every response.
     */
    static final int TOTAL = 32 * 1024 * 1024;

    private static final int CHUNK = 64 * 1024;
    private static final int HEAD = 16;
    private static final long QUIET_MS = 300;

    private final ServerSocket listener;
    private final Thread thread;
    private final AtomicLong written = new AtomicLong();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger served = new AtomicInteger();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final AtomicBoolean closing = new AtomicBoolean();

    AbortTestFixture() throws IOException {
        this.listener = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
        this.thread = new Thread(this::serve, "oss-abort-test-server");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    /**
     * Streams a GET to this server.
     */
    ResponseMessage send(HttpClient client) {
        RequestMessage request = RequestMessage.newBuilder()
                .method("GET")
                .uri(uri())
                .build();
        RequestContext context = RequestContext.empty()
                .put(RequestContext.Key.HTTP_COMPLETION_OPTION, RequestContext.HttpCompletionOption.ResponseHeadersRead)
                .put(RequestContext.Key.READWRITE_TIMEOUT, Duration.ofSeconds(30));
        return client.send(request, context);
    }

    String uri() {
        return "http://127.0.0.1:" + this.listener.getLocalPort() + "/bucket/key";
    }

    /**
     * Reads the first bytes of a streamed body.
     */
    void readHead(InputStream body) throws IOException {
        int read = 0;
        while (read < HEAD) {
            int n = body.read();
            if (n < 0) {
                throw new IOException("the body ended after " + read + " bytes");
            }
            read++;
        }
    }

    long written() {
        return this.written.get();
    }

    int requests() {
        return this.requests.get();
    }

    Throwable failure() {
        return this.failure.get();
    }

    /**
     * Waits until the server stops writing the body.
     */
    void awaitQuiet(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        long previous = -1;
        long quietSince = System.currentTimeMillis();
        while (System.currentTimeMillis() < deadline) {
            if (served.get() > 0 || failure.get() != null) {
                return;
            }
            long now = written.get();
            long nowMs = System.currentTimeMillis();
            if (now != previous) {
                previous = now;
                quietSince = nowMs;
            } else if (nowMs - quietSince >= QUIET_MS) {
                return;
            }
            Thread.sleep(50);
        }
    }

    /**
     * Waits until the ongoing response is either written to the end or broken off.
     */
    void awaitDone(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline
                && served.get() == 0 && failure.get() == null) {
            Thread.sleep(20);
        }
        assertTrue("the server was still serving the body", served.get() > 0 || failure.get() != null);
    }

    /**
     * Waits until the server read {@code count} request heads.
     */
    void awaitRequests(int count, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && requests.get() < count) {
            Thread.sleep(20);
        }
        assertTrue("the server only saw " + requests.get() + " of " + count + " requests",
                requests.get() >= count);
    }

    private void serve() {
        while (!closing.get()) {
            try (Socket socket = listener.accept()) {
                serveConnection(socket);
            } catch (Throwable e) {
                if (!closing.get()) {
                    failure.compareAndSet(null, e);
                }
            }
        }
    }

    private void serveConnection(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        OutputStream out = socket.getOutputStream();
        byte[] chunk = new byte[CHUNK];

        while (!closing.get() && readRequestHead(in)) {
            requests.incrementAndGet();
            served.set(0);
            failure.set(null);
            written.set(0);

            out.write(("HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/octet-stream\r\n"
                    + "Content-Length: " + TOTAL + "\r\n"
                    + "\r\n").getBytes(StandardCharsets.US_ASCII));

            long sent = 0;
            while (sent < TOTAL) {
                sent += CHUNK;
                written.set(sent);
                out.write(chunk);
            }
            served.incrementAndGet();
        }
    }

    /**
     * Reads up to the end of the request head. Returns false when the peer closed the connection.
     */
    private static boolean readRequestHead(InputStream in) throws IOException {
        char[] end = {'\r', '\n', '\r', '\n'};
        int matched = 0;
        while (matched < end.length) {
            int b = in.read();
            if (b < 0) {
                return false;
            }
            if (b == end[matched]) {
                matched++;
            } else {
                matched = b == '\r' ? 1 : 0;
            }
        }
        return true;
    }

    @Override
    public void close() throws IOException {
        closing.set(true);
        listener.close();
    }
}
