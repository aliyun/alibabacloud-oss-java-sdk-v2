package com.aliyun.sdk.service.oss2.encryption.internal;

import com.aliyun.sdk.service.oss2.encryption.CipherData;
import com.aliyun.sdk.service.oss2.encryption.CipherMetadata;
import com.aliyun.sdk.service.oss2.encryption.ContentCipher;
import com.aliyun.sdk.service.oss2.encryption.ContentCipherBuilder;
import com.aliyun.sdk.service.oss2.encryption.CryptoConfiguration;
import com.aliyun.sdk.service.oss2.encryption.Envelope;
import com.aliyun.sdk.service.oss2.encryption.MasterCipher;
import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoScheme;
import com.aliyun.sdk.service.oss2.utils.Base64Utils;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Provider;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * AES-GCM implementation of {@link ContentCipherBuilder}.
 */
public final class GcmContentCipherBuilder implements ContentCipherBuilder {

    private static final String KDF_MAC = "HmacSHA512";
    private static final String SUITE_LABEL = "OSS/" + CryptoHeaders.GCM_COMMIT_V1;
    private static final byte[] SUITE_AAD = SUITE_LABEL.getBytes(StandardCharsets.US_ASCII);
    private static final int MESSAGE_ID_BYTES = 28;
    private static final int COMMITMENT_BYTES = 28;
    private static final byte[] FIXED_IV = {1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1};

    private final MasterCipher masterCipher;
    private final CryptoScheme scheme;
    private final CryptoConfiguration cryptoConfig;
    private final CipherMetadata cipherMetadata;
    private final boolean committing;

    public GcmContentCipherBuilder(MasterCipher masterCipher, CryptoConfiguration cryptoConfig) {
        this(masterCipher, cryptoConfig, false);
    }

    public GcmContentCipherBuilder(MasterCipher masterCipher, CryptoConfiguration cryptoConfig, boolean committing) {
        this.masterCipher = masterCipher;
        this.cryptoConfig = cryptoConfig != null ? cryptoConfig : CryptoConfiguration.DEFAULT;
        this.scheme = CryptoScheme.AES_GCM;
        this.committing = committing;
        this.cipherMetadata = CipherMetadata.newBuilder()
                .wrapAlgorithm(masterCipher.getWrapAlgorithm())
                .cekAlgorithm(committing ? CryptoHeaders.GCM_COMMIT_CEK_ALG : scheme.getContentCipherAlgorithm())
                .matDesc(masterCipher.getMatDesc())
                .build();
    }

    @Override
    public ContentCipher create() {
        SecureRandom random = cryptoConfig.getSecureRandom();
        if (committing) {
            byte[] messageId = new byte[MESSAGE_ID_BYTES];
            random.nextBytes(messageId);
            byte[] dataKey = generateCEK(random).getEncoded();
            try {
                return committingCipher(dataKey, masterCipher.encrypt(dataKey), messageId, null, Cipher.ENCRYPT_MODE);
            } finally {
                Arrays.fill(dataKey, (byte) 0);
            }
        }

        // Generate random IV (12 bytes for GCM)
        byte[] iv = new byte[scheme.getContentCipherIVLength()];
        random.nextBytes(iv);

        // Generate 256-bit AES CEK
        SecretKey cek = generateCEK(random);

        // Wrap CEK and IV via master cipher
        byte[] encryptedKey = masterCipher.encrypt(cek.getEncoded());
        byte[] encryptedIV = masterCipher.encrypt(iv);

        CipherData cipherData = CipherData.newBuilder()
                .key(cek.getEncoded())
                .iv(iv)
                .encryptedKey(encryptedKey)
                .encryptedIV(encryptedIV)
                .build();

        return new GcmContentCipher(cipherData, scheme, cek, iv,
                Cipher.ENCRYPT_MODE, cryptoConfig.getContentCryptoProvider());
    }

    @Override
    public ContentCipher fromEnvelope(Envelope envelope) {
        boolean committedEnvelope = CryptoHeaders.GCM_COMMIT_V1.equals(envelope.format());
        if (committing != committedEnvelope) {
            throw new IllegalArgumentException("GCM envelope does not match the configured key commitment mode");
        }
        if (committing) {
            if (envelope.iv() != null || envelope.authenticationTag() != null) {
                throw new IllegalArgumentException("Unexpected IV or detached tag in a GCM key commitment envelope");
            }
            byte[] messageId = decodeCommitmentField(envelope.messageId(), MESSAGE_ID_BYTES, "message ID");
            byte[] expected = decodeCommitmentField(envelope.keyCommitment(), COMMITMENT_BYTES, "value");
            byte[] encryptedKey = Base64Utils.decodeString(envelope.cipherKey());
            if (encryptedKey == null || encryptedKey.length == 0) {
                throw new IllegalArgumentException("Missing wrapped data key in a GCM key commitment envelope");
            }
            return committingCipher(masterCipher.decrypt(encryptedKey), encryptedKey, messageId, expected,
                    Cipher.DECRYPT_MODE);
        }
        if (envelope.messageId() != null || envelope.keyCommitment() != null) {
            throw new IllegalArgumentException("Unexpected GCM key commitment metadata for a non-committing envelope");
        }

        // Unwrap CEK and IV via master cipher
        byte[] encryptedKey = Base64Utils.decodeString(envelope.cipherKey());
        byte[] encryptedIV = Base64Utils.decodeString(envelope.iv());

        byte[] plainKey = masterCipher.decrypt(encryptedKey);
        byte[] plainIV = masterCipher.decrypt(encryptedIV);

        if (plainKey == null || plainKey.length != scheme.getKeyLengthInBits() / Byte.SIZE
                || plainIV == null || plainIV.length != scheme.getContentCipherIVLength()) {
            throw new IllegalArgumentException("GCM requires a 32-byte CEK and a 12-byte IV");
        }
        SecretKey cek = new SecretKeySpec(plainKey, "AES");

        CipherData cipherData = CipherData.newBuilder()
                .key(plainKey)
                .iv(plainIV)
                .encryptedKey(encryptedKey)
                .encryptedIV(encryptedIV)
                .build();

        return new GcmContentCipher(cipherData, scheme, cek, plainIV,
                Cipher.DECRYPT_MODE, cryptoConfig.getContentCryptoProvider());
    }

    @Override
    public CipherMetadata getCipherMetadata() {
        return cipherMetadata;
    }

    @Override
    public int getAlignLen() {
        return CryptoScheme.BLOCK_SIZE;
    }

    // ==================== Private helpers ====================

    private GcmContentCipher committingCipher(byte[] dataKey, byte[] encryptedKey, byte[] messageId,
                                               byte[] expected, int mode) {
        int keyLength = scheme.getKeyLengthInBits() / Byte.SIZE;
        if (dataKey == null || dataKey.length != keyLength) {
            throw new IllegalArgumentException("GCM key commitment requires a 32-byte data key");
        }
        Provider provider = cryptoConfig.getContentCryptoProvider();
        try {
            Mac mac = provider == null ? Mac.getInstance(KDF_MAC) : Mac.getInstance(KDF_MAC, provider);
            mac.init(new SecretKeySpec(messageId, KDF_MAC));
            byte[] prk = mac.doFinal(dataKey);
            try {
                mac.init(new SecretKeySpec(prk, KDF_MAC));
            } finally {
                Arrays.fill(prk, (byte) 0);
            }
            byte[] commitment = expand(mac, "/COMMITKEY", COMMITMENT_BYTES);
            if (expected != null && !MessageDigest.isEqual(commitment, expected)) {
                throw new IllegalStateException("GCM key commitment validation failed");
            }
            byte[] derived = expand(mac, "/DERIVEKEY", keyLength);
            try {
                CipherData cipherData = CipherData.newBuilder().key(derived).iv(FIXED_IV)
                        .encryptedKey(encryptedKey).build();
                return new GcmContentCipher(cipherData, scheme, new SecretKeySpec(derived, "AES"), FIXED_IV, mode,
                        provider, SUITE_AAD, Base64Utils.encodeToString(messageId), Base64Utils.encodeToString(commitment));
            } finally {
                Arrays.fill(derived, (byte) 0);
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to derive GCM key commitment material", e);
        }
    }

    private static byte[] expand(Mac mac, String label, int length) {
        // Both outputs fit in the first HKDF-Expand block (HMAC-SHA-512).
        mac.update((SUITE_LABEL + label).getBytes(StandardCharsets.US_ASCII));
        mac.update((byte) 1);
        byte[] block = mac.doFinal();
        try {
            return Arrays.copyOf(block, length);
        } finally {
            Arrays.fill(block, (byte) 0);
        }
    }

    private static byte[] decodeCommitmentField(String base64, int length, String field) {
        String error = "GCM key commitment " + field + " must be " + length + " Base64-encoded bytes";
        byte[] bytes;
        try {
            bytes = base64 == null ? null : Base64Utils.decodeString(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(error, e);
        }
        if (bytes == null || bytes.length != length) {
            throw new IllegalArgumentException(error);
        }
        return bytes;
    }

    private SecretKey generateCEK(SecureRandom random) {
        try {
            KeyGenerator generator = KeyGenerator.getInstance(scheme.getKeyGeneratorAlgorithm());
            generator.init(scheme.getKeyLengthInBits(), random);
            return generator.generateKey();
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate CEK: " + e.getMessage(), e);
        }
    }
}
