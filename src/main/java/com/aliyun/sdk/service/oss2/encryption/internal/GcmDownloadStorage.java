package com.aliyun.sdk.service.oss2.encryption.internal;

import com.aliyun.sdk.service.oss2.transport.BinaryDataConsumerSupplier;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A non-replayable ciphertext receiver. The worker owns cleanup once it starts reading. */
public final class GcmDownloadStorage implements BinaryDataConsumerSupplier, WritableByteChannel {
    private final long limit;
    private final Path path;
    private final FileChannel file;
    private final ByteArrayOutputStream memory;
    private final byte[] scratch;
    private long size;
    private boolean receiving;
    private boolean processing;
    private InputStream reader;
    private boolean closed;
    private IOException failure;

    public GcmDownloadStorage(long limit, boolean spool) throws IOException {
        this.limit = limit;
        if (spool) {
            Path temp = Files.createTempFile("oss-gcm-", ".ciphertext");
            try {
                file = FileChannel.open(temp, StandardOpenOption.WRITE);
            } catch (IOException | RuntimeException e) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
                throw e;
            }
            path = temp;
            memory = null;
            scratch = null;
        } else {
            path = null;
            file = null;
            memory = new ByteArrayOutputStream();
            scratch = new byte[8192];
        }
    }

    @Override
    public synchronized Object get() {
        if (closed || processing || receiving) {
            throw new IllegalStateException("A GCM download receiver cannot be reused");
        }
        receiving = true;
        return this;
    }

    @Override
    public boolean autoRelease() {
        return false;
    }

    @Override
    public boolean isReplayable() {
        return false;
    }

    @Override
    public synchronized boolean isOpen() {
        return !closed && !processing;
    }

    @Override
    public synchronized int write(ByteBuffer src) throws IOException {
        if (!isOpen() || failure != null) {
            throw new IOException("GCM download receiver is no longer writable");
        }
        int count = src.remaining();
        try {
            if (count > limit - size) {
                throw new IOException("GCM response exceeds the configured buffer size or ciphertext length limit of "
                        + limit + " bytes");
            }
            while (src.hasRemaining()) {
                if (file != null) {
                    if (file.write(src) <= 0) {
                        throw new IOException("Unable to write the GCM ciphertext spool");
                    }
                } else {
                    int chunk = Math.min(src.remaining(), scratch.length);
                    src.get(scratch, 0, chunk);
                    memory.write(scratch, 0, chunk);
                }
            }
            size += count;
            return count;
        } catch (IOException e) {
            failure = e;
            throw e;
        }
    }

    public synchronized InputStream open(long length) throws IOException {
        if (!isOpen()) {
            throw new IOException("GCM download receiver is closed");
        }
        if (failure != null) {
            throw failure;
        }
        if (!receiving && length != 0) {
            throw new IOException("GCM async download requires transport support for the response consumer supplier");
        }
        if (size != length) {
            throw new IOException("GCM response does not match its declared Content-Length");
        }
        if (file == null) {
            reader = new ByteArrayInputStream(memory.toByteArray());
        } else {
            file.close();
            reader = Files.newInputStream(path);
        }
        processing = true;
        return reader;
    }

    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            try (FileChannel receiver = file; InputStream input = reader) {
                reader = null;
            } finally {
                if (path != null) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}