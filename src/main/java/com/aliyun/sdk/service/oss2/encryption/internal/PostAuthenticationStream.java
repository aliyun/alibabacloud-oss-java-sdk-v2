package com.aliyun.sdk.service.oss2.encryption.internal;

import com.aliyun.sdk.service.oss2.encryption.VerifiableInputStream;
import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoCipher;
import com.aliyun.sdk.service.oss2.encryption.crypto.GcmCryptoScheme;
import com.aliyun.sdk.service.oss2.transport.Abortable;

import javax.crypto.Cipher;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;

/** Splits 96-bit-nonce GCM counter-mode decryption from tag verification. */
final class PostAuthenticationStream extends VerifiableInputStream implements Abortable {
    private static final int TAG_LENGTH = GcmCryptoScheme.GCM_TAG_LENGTH;
    private final InputStream input;
    private final Cipher counter;
    private CryptoCipher authenticator;
    private final byte[] buffer = new byte[8192];
    private final byte[] expectedTag = new byte[TAG_LENGTH];
    private long remaining;
    private long pending;
    private long pendingCounter;
    private byte[] plaintext;
    private int offset;
    private boolean eof;
    private boolean closed;
    private boolean started;
    private volatile boolean aborted;
    private boolean verified;
    private IOException failure;

    PostAuthenticationStream(InputStream input, Cipher counter, CryptoCipher authenticator,
                             long plaintextLength) {
        this.input = input;
        this.counter = counter;
        this.authenticator = authenticator;
        this.remaining = plaintextLength;
    }

    @Override
    public int read() throws IOException {
        return ready() ? plaintext[offset++] & 0xff : -1;
    }

    @Override
    public int read(byte[] target, int start, int count) throws IOException {
        if (start < 0 || count < 0 || start > target.length - count) {
            throw new IndexOutOfBoundsException();
        }
        if (count == 0) {
            return 0;
        }
        if (!ready()) {
            return -1;
        }
        int size = Math.min(count, plaintext.length - offset);
        System.arraycopy(plaintext, offset, target, start, size);
        offset += size;
        return size;
    }

    @Override
    protected boolean isAtStart() {
        return !started && !closed && !aborted;
    }

    private boolean ready() throws IOException {
        started = true;
        if (aborted) {
            throw new IOException("GCM download was aborted");
        }
        if (failure != null) {
            throw failure;
        }
        if (closed) {
            throw new IOException("GCM download stream is closed");
        }
        try {
            while (plaintext == null || offset == plaintext.length) {
                if (eof) {
                    return false;
                }
                if (remaining == 0) {
                    int received = 0;
                    while (received < TAG_LENGTH) {
                        received += readChunk(expectedTag, received, TAG_LENGTH - received);
                    }
                    if (input.read() != -1) {
                        throw new IOException("GCM response exceeds its declared Content-Length");
                    }
                    eof = true;
                    return false;
                }
                int count = readChunk(buffer, 0, (int) Math.min(buffer.length, remaining));
                remaining -= count;
                plaintext = remaining == 0 ? counter.doFinal(buffer, 0, count) : counter.update(buffer, 0, count);
                offset = 0;
                pendingCounter += count - (plaintext == null ? 0 : plaintext.length);
                if (pendingCounter < 0 || pendingCounter >= TAG_LENGTH || (remaining == 0 && pendingCounter != 0)) {
                    throw new IOException("The configured provider does not stream GCM counter-mode decryption");
                }
                if (plaintext != null && plaintext.length != 0) {
                    // GCM encryption regenerates the same ciphertext from the CTR output. Only its tag is used.
                    byte[] regenerated = authenticator.update(plaintext, 0, plaintext.length);
                    pending += plaintext.length - (regenerated == null ? 0 : regenerated.length);
                    if (pending < 0 || pending >= TAG_LENGTH) {
                        throw new IOException("The configured provider does not stream GCM encryption");
                    }
                }
            }
            return true;
        } catch (GeneralSecurityException | RuntimeException error) {
            throw fail(new IOException("Unable to process GCM response", error));
        } catch (IOException error) {
            throw fail(error);
        }
    }

    private int readChunk(byte[] target, int start, int length) throws IOException {
        int count = input.read(target, start, length);
        if (count == 0) {
            int value = input.read();
            if (value >= 0) {
                target[start] = (byte) value;
                return 1;
            }
        }
        if (count <= 0) {
            throw new EOFException("GCM response is shorter than its declared Content-Length");
        }
        return count;
    }

    @Override
    public synchronized void verify() throws IOException {
        if (aborted) {
            throw new IOException("GCM download was aborted");
        }
        if (verified) {
            return;
        }
        if (failure != null) {
            throw failure;
        }
        if (!eof) {
            throw new IOException("Read the complete GCM download to EOF before verification");
        }
        try {
            byte[] last = authenticator.doFinal();
            if (last.length != pending + TAG_LENGTH || !MessageDigest.isEqual(expectedTag,
                    Arrays.copyOfRange(last, last.length - TAG_LENGTH, last.length))) {
                throw new IOException("GCM authentication failed");
            }
            verified = true;
        } catch (GeneralSecurityException | RuntimeException error) {
            throw fail(new IOException("GCM authentication failed", error));
        } catch (IOException error) {
            throw fail(error);
        } finally {
            authenticator = null;
        }
    }

    private IOException fail(IOException error) {
        failure = error;
        try {
            close();
        } catch (IOException closeError) {
            error.addSuppressed(closeError);
        }
        return error;
    }

    @Override
    public synchronized void abort() {
        if (!aborted) {
            aborted = true;
            if (input instanceof Abortable) {
                ((Abortable) input).abort();
            } else {
                try {
                    input.close();
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
        }
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            plaintext = null;
            if (!eof) {
                authenticator = null;
            }
            input.close();
        }
    }
}