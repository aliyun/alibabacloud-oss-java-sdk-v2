package com.aliyun.sdk.service.oss2.encryption.crypto;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.security.Provider;

/**
 * AES-GCM implementation of {@link CryptoScheme}.
 * <p>
 * Uses AES-256-GCM with 12-byte IV and 16-byte authentication tag.
 */
public class GcmCryptoScheme extends CryptoScheme {
    public static final int GCM_IV_LENGTH = 12; // 96 bits recommended for GCM
    public static final int GCM_TAG_LENGTH = 16; // 128 bits authentication tag
    public static final long MAX_PLAINTEXT_LENGTH = (1L << 36) - 32;

    @Override
    public String getKeyGeneratorAlgorithm() {
        return "AES";
    }

    @Override
    public int getKeyLengthInBits() {
        return 256;
    }

    @Override
    public String getContentCipherAlgorithm() {
        return "AES/GCM/NoPadding";
    }

    @Override
    public int getContentCipherIVLength() {
        return GCM_IV_LENGTH;
    }

    @Override
    public byte[] adjustIV(byte[] iv, long dataStartPos) {
        if (dataStartPos != 0) {
            throw new UnsupportedOperationException("GCM mode does not support offsets");
        }
        if (iv.length != GCM_IV_LENGTH) {
            throw new IllegalArgumentException("GCM requires a 12-byte IV");
        }
        return iv;
    }

    @Override
    public CryptoCipher createCryptoCipher(SecretKey cek, byte[] iv, int cipherMode, Provider provider) {
        try {
            Cipher cipher = provider != null
                    ? Cipher.getInstance(getContentCipherAlgorithm(), provider)
                    : Cipher.getInstance(getContentCipherAlgorithm());
            GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_TAG_LENGTH * 8, adjustIV(iv, 0));
            cipher.init(cipherMode, cek, gcmSpec);
            return newCryptoCipher(cipher, cek, cipherMode);
        } catch (Exception e) {
            throw new RuntimeException("Unable to build GCM cipher: " + e.getMessage(), e);
        }
    }
}
