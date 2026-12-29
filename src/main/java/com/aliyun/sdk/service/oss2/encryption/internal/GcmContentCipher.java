package com.aliyun.sdk.service.oss2.encryption.internal;

import com.aliyun.sdk.service.oss2.encryption.CipherData;
import com.aliyun.sdk.service.oss2.encryption.ContentCipher;
import com.aliyun.sdk.service.oss2.encryption.VerifiableInputStream;
import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoCipher;
import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoScheme;
import com.aliyun.sdk.service.oss2.encryption.crypto.GcmCryptoScheme;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.SecretKey;
import java.io.IOException;
import java.io.InputStream;
import java.security.Provider;
import java.util.Arrays;
import java.util.Map;

/**
 * AES-GCM implementation of {@link ContentCipher}.
 */
public final class GcmContentCipher implements ContentCipher {

    private final CipherData cipherData;
    private final CryptoScheme scheme;
    private final SecretKey cek;
    private final byte[] iv;
    private final int cipherMode;
    private final Provider provider;
    private final byte[] aad;
    private final String messageId;
    private final String keyCommitment;
    private boolean used;

    GcmContentCipher(CipherData cipherData, CryptoScheme scheme, SecretKey cek,
                      byte[] iv, int cipherMode, Provider provider) {
        this(cipherData, scheme, cek, iv, cipherMode, provider, null, null, null);
    }

    GcmContentCipher(CipherData cipherData, CryptoScheme scheme, SecretKey cek,
                     byte[] iv, int cipherMode, Provider provider, byte[] aad,
                     String messageId, String keyCommitment) {
        this.cipherData = cipherData;
        this.scheme = scheme;
        this.cek = cek;
        this.iv = Arrays.copyOf(iv, iv.length);
        this.cipherMode = cipherMode;
        this.provider = provider;
        this.aad = aad == null ? null : aad.clone();
        this.messageId = messageId;
        this.keyCommitment = keyCommitment;
    }

    public void writeEnvelopeMetadata(Map<String, String> metadata) {
        String algorithm = metadata.get(CryptoHeaders.CRYPTO_CEK_ALG);
        String format = messageId == null ? CryptoHeaders.GCM_TAIL_V1 : CryptoHeaders.GCM_COMMIT_V2;
        metadata.put(CryptoHeaders.CRYPTO_CEK_ALG, algorithm + CryptoHeaders.GCM_FORMAT_SEPARATOR + format);
        if (messageId != null) {
            metadata.put(CryptoHeaders.CRYPTO_IV, messageId + CryptoHeaders.GCM_FORMAT_SEPARATOR + keyCommitment);
        }
    }

    @Override
    public InputStream encryptContent(InputStream body) {
        throw new UnsupportedOperationException("GCM requires whole-object encryption");
    }

    @Override
    public InputStream decryptContent(InputStream body) {
        throw new UnsupportedOperationException("GCM requires whole-object authentication");
    }

    @Override
    public byte[] encryptBytes(byte[] plaintext) {
        return doCrypt(plaintext, Cipher.ENCRYPT_MODE);
    }

    @Override
    public byte[] decryptBytes(byte[] ciphertext) {
        return doCrypt(ciphertext, Cipher.DECRYPT_MODE);
    }

    @Override
    public CipherData getCipherData() {
        return cipherData;
    }

    @Override
    public GcmContentCipher clone() {
        throw new UnsupportedOperationException("A GCM cipher cannot be cloned");
    }

    @Override
    public void seekTo(long offset) {
        // GCM is not streamable like CTR, so seeking is not supported
        throw new UnsupportedOperationException("GCM mode does not support seeking");
    }

    @Override
    public int getAlignLen() {
        return CryptoScheme.BLOCK_SIZE;
    }

    // ==================== Private helpers ====================

    private CryptoCipher takeCipher(int expectedMode) {
        claim(expectedMode);
        return newCipher(expectedMode);
    }

    private synchronized void claim(int expectedMode) {
        if (cipherMode != expectedMode) {
            throw new IllegalStateException(
                    "ContentCipher was created for " + (cipherMode == Cipher.ENCRYPT_MODE ? "encryption" : "decryption")
                            + " but " + (expectedMode == Cipher.ENCRYPT_MODE ? "encrypt" : "decrypt") + " was called");
        }
        if (used) {
            throw new IllegalStateException("A GCM cipher can only be used once");
        }
        used = true;
    }

    private CryptoCipher newCipher(int mode) {
        CryptoCipher cipher = scheme.createCryptoCipher(cek, iv, mode, provider);
        if (aad != null) {
            cipher.updateAAD(aad);
        }
        return cipher;
    }

    public VerifiableInputStream openPostDownload(
            InputStream input, long plaintextLength) {
        claim(Cipher.DECRYPT_MODE);
        try {
            // For a 96-bit IV, GCM's first payload counter is IV || 00 00 00 02.
            // The GCM message length limit ensures that the low 32 bits never wrap.
            byte[] initialCounter = Arrays.copyOf(iv, 16);
            initialCounter[15] = 2;
            Cipher counter = provider == null ? Cipher.getInstance("AES/CTR/NoPadding")
                    : Cipher.getInstance("AES/CTR/NoPadding", provider);
            counter.init(Cipher.DECRYPT_MODE, cek, new javax.crypto.spec.IvParameterSpec(initialCounter));
            return new PostAuthenticationStream(input, counter, newCipher(Cipher.ENCRYPT_MODE),
                    plaintextLength);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("Unable to initialize GCM post-download authentication", e);
        }
    }

    public CryptoCipher beginUpload() {
        return takeCipher(Cipher.ENCRYPT_MODE);
    }

    public static final class UploadStream extends InputStream {
        private final InputStream input;
        private final CryptoCipher cipher;
        private final long length;
        private final boolean last;
        private final byte[] buffer = new byte[8192];
        private long remaining;
        private long produced;
        private long delivered;
        private byte[] output;
        private int offset;
        private boolean finished;
        private boolean failed;
        private volatile boolean closed;

        public UploadStream(InputStream input, CryptoCipher cipher, long length, boolean last) {
            this.input = input;
            this.cipher = cipher;
            this.length = length;
            this.remaining = length;
            this.last = last;
        }

        public long encryptedLength() {
            return length + (last ? GcmCryptoScheme.GCM_TAG_LENGTH : 0);
        }

        public void requireFullyConsumed() {
            if (!finished || delivered != encryptedLength()) {
                throw new IllegalStateException("GCM request body was not fully consumed");
            }
        }

        @Override
        public int read() throws IOException {
            if (!ready()) {
                return -1;
            }
            delivered++;
            return output[offset++] & 0xff;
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
            int size = Math.min(count, output.length - offset);
            System.arraycopy(output, offset, target, start, size);
            offset += size;
            delivered += size;
            return size;
        }

        private boolean ready() throws IOException {
            if (closed || failed) {
                throw new IOException("GCM upload stream cannot be replayed after closing or failing");
            }
            try {
                return loadOutput();
            } catch (IOException | RuntimeException | Error e) {
                failed = true;
                throw e;
            }
        }

        private boolean loadOutput() throws IOException {
            while (output == null || offset == output.length) {
                if (finished) {
                    return false;
                }
                if (remaining > 0) {
                    int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (count == 0) {
                        int next = input.read();
                        count = next == -1 ? -1 : 1;
                        buffer[0] = (byte) next;
                    }
                    if (count < 0) {
                        throw new IOException("GCM request body is shorter than its declared length");
                    }
                    remaining -= count;
                    if (remaining == 0 && input.read() != -1) {
                        throw new IOException("GCM request body is longer than its declared length");
                    }
                    setOutput(cipher.update(buffer, 0, count));
                    if (produced > length - remaining || length - remaining - produced > buffer.length) {
                        throw new IOException("GCM provider did not produce streaming ciphertext");
                    }
                    if (!last && remaining == 0) {
                        finish();
                    }
                } else {
                    if (length == 0 && input.read() != -1) {
                        throw new IOException("GCM request body is longer than its declared length");
                    }
                    try {
                        setOutput(last ? cipher.doFinal() : null);
                    } catch (IllegalBlockSizeException | BadPaddingException e) {
                        throw new IOException("GCM encryption failed", e);
                    }
                    finish();
                }
            }
            return true;
        }

        private void setOutput(byte[] value) {
            output = value;
            offset = 0;
            if (value != null) {
                produced += value.length;
            }
        }

        private void finish() throws IOException {
            if (produced != encryptedLength()) {
                throw new IOException("Unexpected GCM ciphertext length");
            }
            finished = true;
        }

        @Override
        public synchronized void close() throws IOException {
            if (!closed) {
                closed = true;
                input.close();
            }
        }
    }

    private byte[] doCrypt(byte[] input, int mode) {
        CryptoCipher cipher = takeCipher(mode);
        try {
            return cipher.doFinal(input);
        } catch (IllegalBlockSizeException | BadPaddingException e) {
            throw new IllegalStateException(mode == Cipher.DECRYPT_MODE
                    ? "GCM authentication failed" : "GCM encryption failed", e);
        }
    }
}
