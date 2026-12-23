package com.aliyun.sdk.service.oss2.encryption;

import java.util.Objects;

/**
 * Enhanced configuration for client-side encryption with algorithm selection.
 */
public final class EnhancedEncryptionConfiguration {

    private final MasterCipher masterCipher;
    private final CryptoConfiguration cryptoConfig;
    private final ContentEncryptionAlgorithm algorithm;

    private EnhancedEncryptionConfiguration(Builder builder) {
        this.masterCipher = Objects.requireNonNull(builder.masterCipher, "masterCipher must not be null");
        this.cryptoConfig = builder.cryptoConfig;
        this.algorithm = builder.algorithm;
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

    public ContentEncryptionAlgorithm algorithm() {
        return algorithm;
    }

    public static Builder newBuilder() {
        return new Builder();
    }

    public static class Builder {
        private MasterCipher masterCipher;
        private CryptoConfiguration cryptoConfig;
        private ContentEncryptionAlgorithm algorithm = ContentEncryptionAlgorithm.AES_CTR;

        public Builder masterCipher(MasterCipher value) {
            this.masterCipher = value;
            return this;
        }

        public Builder cryptoConfig(CryptoConfiguration value) {
            this.cryptoConfig = value;
            return this;
        }

        public Builder algorithm(ContentEncryptionAlgorithm value) {
            this.algorithm = value;
            return this;
        }

        public EnhancedEncryptionConfiguration build() {
            return new EnhancedEncryptionConfiguration(this);
        }
    }
}
