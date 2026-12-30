package com.aliyun.sdk.service.oss2.encryption;

import com.aliyun.sdk.service.oss2.encryption.crypto.GcmCryptoScheme;

import java.util.Objects;

/**
 * Configuration for client-side encryption.
 */
public final class EncryptionConfiguration {

    private static final long DEFAULT_BUFFER_SIZE_BYTES = 64L * 1024 * 1024;
    private static final long MIN_BUFFER_SIZE_BYTES = GcmCryptoScheme.GCM_TAG_LENGTH;
    private static final long MAX_BUFFER_SIZE_BYTES = (1L << 36) - 32;

    private final MasterCipher masterCipher;
    private final CryptoConfiguration cryptoConfig;
    private final ContentEncryptionAlgorithm algorithm;
    private final long bufferSize;
    private final boolean postDownloadAuthentication;
    private final boolean unauthenticatedGcmRangeReads;

    private EncryptionConfiguration(Builder builder) {
        this.masterCipher = Objects.requireNonNull(builder.masterCipher, "masterCipher must not be null");
        this.cryptoConfig = builder.cryptoConfig;
        this.algorithm = builder.algorithm;
        this.bufferSize = builder.bufferSize;
        this.postDownloadAuthentication = builder.postDownloadAuthentication;
        this.unauthenticatedGcmRangeReads = builder.unauthenticatedGcmRangeReads;
        if (postDownloadAuthentication && unauthenticatedGcmRangeReads) {
            throw new IllegalArgumentException("Post-download authentication and unauthenticated GCM range reads cannot both be enabled");
        }
    }

    public MasterCipher masterCipher() {
        return masterCipher;
    }

    /**
     * Returns the crypto configuration, or {@code null} if not set
     * (defaults will be used by {@link ContentCipherBuilder}).
     */
    public CryptoConfiguration cryptoConfig() {
        return cryptoConfig;
    }

    /**
     * Returns the client's content encryption algorithm. The default is AES-256-CTR.
     */
    public ContentEncryptionAlgorithm algorithm() {
        return algorithm;
    }

    /**
     * Returns the maximum response body size in bytes for buffered GCM downloads. The default is 64 MiB.
     */
    public long bufferSize() {
        return bufferSize;
    }

    /** Returns whether synchronous GCM downloads require explicit post-download verification. */
    public boolean postDownloadAuthentication() {
        return postDownloadAuthentication;
    }

    /** Returns whether synchronous GCM range reads may expose plaintext without authenticating it. */
    public boolean unauthenticatedGcmRangeReads() {
        return unauthenticatedGcmRangeReads;
    }

    public static Builder newBuilder() {
        return new Builder();
    }

    public static class Builder {
        private MasterCipher masterCipher;
        private CryptoConfiguration cryptoConfig;
        private ContentEncryptionAlgorithm algorithm = ContentEncryptionAlgorithm.AES_CTR;
        private long bufferSize = DEFAULT_BUFFER_SIZE_BYTES;
        private boolean postDownloadAuthentication;
        private boolean unauthenticatedGcmRangeReads;

        /**
         * Allows single-range synchronous GCM GetObject requests without authenticating the returned content.
         * Disabled by default. A range read cannot verify the whole-object tag, and tampering with the
         * ciphertext can change the returned plaintext without detection. Key commitment is still checked
         * for committing objects. Full-object downloads are still authenticated. This option cannot be
         * combined with {@link #enablePostDownloadAuthentication(boolean)}.
         */
        public Builder enableUnauthenticatedGcmRangeReads(boolean enabled) {
            this.unauthenticatedGcmRangeReads = enabled;
            return this;
        }

        /** Enables explicit verification after a synchronous GCM download. */
        public Builder enablePostDownloadAuthentication(boolean enabled) {
            this.postDownloadAuthentication = enabled;
            return this;
        }

        public Builder masterCipher(MasterCipher value) {
            this.masterCipher = value;
            return this;
        }

        public Builder cryptoConfig(CryptoConfiguration value) {
            this.cryptoConfig = value;
            return this;
        }

        /**
         * Selects the content encryption algorithm. GCM downloads require a valid GCM envelope.
         */
        public Builder algorithm(ContentEncryptionAlgorithm value) {
            this.algorithm = Objects.requireNonNull(value, "algorithm must not be null");
            return this;
        }

        /**
         * Sets the maximum response body size in bytes for buffered GCM downloads. The default is 64 MiB.
         * <p>A tag appended to the ciphertext counts toward this limit. This setting does not affect uploads or
         * CTR downloads. Buffered GCM downloads still authenticate the object before returning any plaintext,
         * and remain subject to Java array capacity and available heap memory.</p>
         *
         * @param bytes the maximum response body size, from 16 to 68,719,476,704 bytes inclusive
         * @return this builder
         * @throws IllegalArgumentException if the size is outside the supported range
         */
        public Builder setBufferSize(long bytes) {
            if (bytes < MIN_BUFFER_SIZE_BYTES || bytes > MAX_BUFFER_SIZE_BYTES) {
                throw new IllegalArgumentException("setBufferSize requires a value between "
                        + MIN_BUFFER_SIZE_BYTES + " and " + MAX_BUFFER_SIZE_BYTES + " bytes");
            }
            this.bufferSize = bytes;
            return this;
        }

        public EncryptionConfiguration build() {
            return new EncryptionConfiguration(this);
        }
    }
}
