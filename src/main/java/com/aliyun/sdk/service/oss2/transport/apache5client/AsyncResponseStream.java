package com.aliyun.sdk.service.oss2.transport.apache5client;

import org.apache.hc.core5.http.nio.CapacityChannel;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.Objects;

/** Bounded bridge from the HTTP reactor to a blocking response body reader. */
final class AsyncResponseStream extends InputStream {
    private static final int INITIAL_WINDOW = 65_535;
    private static final int RECEIVE_WINDOW = 32 * 1024;
    // Reserve room for the initial window and bytes already buffered in the TLS and HTTP decoders.
    private final byte[] buffer = new byte[128 * 1024];
    private final Runnable cancel;
    private CapacityChannel capacity;
    private int position;
    private int size;
    private int outstanding = INITIAL_WINDOW;
    private boolean done;
    private boolean closed;
    private IOException failure;

    AsyncResponseStream(Runnable cancel) {
        this.cancel = cancel;
    }

    void updateCapacity(CapacityChannel channel) throws IOException {
        int increment;
        synchronized (this) {
            capacity = channel;
            increment = reserveCapacity();
        }
        if (increment > 0) {
            channel.update(increment);
        }
    }

    private int reserveCapacity() {
        int available = RECEIVE_WINDOW - size;
        int increment = available - outstanding;
        // Apache HTTP/1 re-enables reads on any positive increment, even if its window remains negative.
        // Wait for enough room to restore a positive window before waking the reactor.
        if (done || closed || capacity == null || available < RECEIVE_WINDOW / 2 || increment <= 0) {
            return 0;
        }
        outstanding += increment;
        return increment;
    }

    synchronized void accept(ByteBuffer source) throws IOException {
        if (closed) {
            throw new IOException("Async response body is closed");
        }
        int count = source.remaining();
        if (count > buffer.length - size) {
            throw new IOException("Async response exceeded its receive window (buffered=" + size
                    + ", incoming=" + count + ", outstanding=" + outstanding + ")");
        }
        int end = (position + size) % buffer.length;
        int first = Math.min(count, buffer.length - end);
        source.get(buffer, end, first);
        source.get(buffer, 0, count - first);
        size += count;
        outstanding -= count;
        notifyAll();
    }

    synchronized void finish() {
        done = true;
        capacity = null;
        notifyAll();
    }

    synchronized void fail(Throwable cause) {
        if (!done) {
            failure = cause instanceof IOException ? (IOException) cause : new IOException("Async response failed", cause);
            finish();
        }
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
        CapacityChannel channel;
        int increment;
        int count;
        synchronized (this) {
            count = readBuffered(target, offset, length);
            channel = capacity;
            increment = count > 0 ? reserveCapacity() : 0;
        }
        if (increment > 0) {
            channel.update(increment);
        }
        return count;
    }

    private int readBuffered(byte[] target, int offset, int length) throws IOException {
        Objects.requireNonNull(target, "target");
        if (offset < 0 || length < 0 || offset > target.length - length) {
            throw new IndexOutOfBoundsException();
        }
        if (length == 0) {
            return 0;
        }
        while (size == 0 && !done && !closed) {
            try {
                wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                InterruptedIOException interrupted = new InterruptedIOException("Interrupted while reading the async response");
                interrupted.initCause(e);
                throw interrupted;
            }
        }
        if (closed) {
            throw new IOException("Async response body is closed");
        }
        if (failure != null) {
            throw failure;
        }
        if (size == 0) {
            return -1;
        }
        int count = Math.min(length, size);
        int first = Math.min(count, buffer.length - position);
        System.arraycopy(buffer, position, target, offset, first);
        System.arraycopy(buffer, 0, target, offset + first, count - first);
        position = (position + count) % buffer.length;
        size -= count;
        return count;
    }

    @Override
    public void close() {
        boolean abort;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            size = 0;
            capacity = null;
            abort = !done;
            notifyAll();
        }
        if (abort) {
            cancel.run();
        }
    }
}
