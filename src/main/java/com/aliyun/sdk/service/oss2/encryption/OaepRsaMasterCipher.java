package com.aliyun.sdk.service.oss2.encryption;

import com.aliyun.sdk.service.oss2.encryption.crypto.CryptoRuntime;
import com.aliyun.sdk.service.oss2.encryption.internal.CryptoUtils;
import com.aliyun.sdk.service.oss2.utils.Base64Utils;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPrivateKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * A {@link MasterCipher} implementation that wraps/unwraps data keys with RSA OAEP.
 * <p>
 * Supports OAEP with SHA-256 hash function for enhanced security.
 */
public final class OaepRsaMasterCipher implements MasterCipher {

    public static final String WRAP_ALGORITHM_SHA256 = "RSA/None/OAEPWithSHA-256AndMGF1Padding";
    private static final String TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding";
    private static final OAEPParameterSpec OAEP_SHA256 = new OAEPParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

    private final RSAPublicKey publicKey;
    private final RSAPrivateKey privateKey;
    private final String matDesc;
    private final Function<byte[], byte[]> remoteDecryptor;

    // Additional key pairs for decryption key rotation (insertion order)
    private final LinkedHashMap<KeyPair, String> additionalKeyPairs = new LinkedHashMap<>();

    private OaepRsaMasterCipher(RSAPublicKey publicKey, RSAPrivateKey privateKey,
                               Map<String, String> description, Function<byte[], byte[]> remoteDecryptor) {
        this.publicKey = publicKey;
        this.privateKey = privateKey;
        this.matDesc = (description == null || description.isEmpty())
                ? null
                : CryptoUtils.toJsonString(description);
        this.remoteDecryptor = remoteDecryptor;
    }

    /**
     * Creates an RSA master cipher from PEM-encoded keys using OAEP-SHA256.
     *
     * @param publicKeyPem  X.509 PEM public key, or {@code null} for decrypt-only
     * @param privateKeyPem PKCS#8 PEM private key, or {@code null} for encrypt-only
     * @param description   material description for key identification; may be {@code null}
     */
    public static OaepRsaMasterCipher ofSha256(String publicKeyPem, String privateKeyPem,
                                               Map<String, String> description) {
        RSAPublicKey pub = (publicKeyPem != null && !publicKeyPem.isEmpty())
                ? parsePublicKeyFromPem(publicKeyPem) : null;
        RSAPrivateKey priv = (privateKeyPem != null && !privateKeyPem.isEmpty())
                ? parsePrivateKeyFromPemPKCS8(privateKeyPem) : null;
        return new OaepRsaMasterCipher(pub, priv, description, null);
    }

    /**
     * Creates an RSA master cipher from a {@link KeyPair} using OAEP-SHA256.
     *
     * @param keyPair     the RSA key pair
     * @param description material description; may be {@code null}
     */
    public static OaepRsaMasterCipher ofSha256(KeyPair keyPair, Map<String, String> description) {
        RSAPublicKey pub = (RSAPublicKey) keyPair.getPublic();
        RSAPrivateKey priv = (RSAPrivateKey) keyPair.getPrivate();
        return new OaepRsaMasterCipher(pub, priv, description, null);
    }

    /**
     * Wraps keys with a local RSA public key and delegates unwrapping to a remote key service,
     * so the private key does not need to be stored locally.
     * The callback accepts OAEP ciphertext and returns raw plaintext bytes. For KMS, use
     * {@code RSAES_OAEP_SHA_256}. The callback must support concurrent calls if used by multiple threads.
     */
    public static OaepRsaMasterCipher ofSha256WithRemoteDecryptor(
            RSAPublicKey publicKey, Map<String, String> description, Function<byte[], byte[]> decryptor) {
        return new OaepRsaMasterCipher(publicKey, null, description,
                Objects.requireNonNull(decryptor, "decryptor"));
    }

    /**
     * Adds an additional key pair for decryption key rotation.
     *
     * @param keyPair     the RSA key pair
     * @param description material description for this key pair
     */
    public void addKeyPair(KeyPair keyPair, Map<String, String> description) {
        String desc = (description == null || description.isEmpty())
                ? null
                : CryptoUtils.toJsonString(description);
        additionalKeyPairs.put(keyPair, desc);
    }

    @Override
    public byte[] encrypt(byte[] plaintext) {
        if (publicKey == null) {
            throw new IllegalStateException("Public key is not configured for encryption");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, publicKey, OAEP_SHA256, new SecureRandom());
            return cipher.doFinal(plaintext);
        } catch (Exception e) {
            throw new RuntimeException("Unable to encrypt with RSA public key: " + e.getMessage(), e);
        }
    }

    @Override
    public byte[] decrypt(byte[] ciphertext) {
        if (remoteDecryptor != null) {
            return Objects.requireNonNull(remoteDecryptor.apply(ciphertext), "remote decryptor returned null");
        }
        // Try primary key first
        if (privateKey != null) {
            try {
                return doDecrypt(privateKey, ciphertext);
            } catch (Exception ignored) {
                // Fall through to additional key pairs
            }
        }

        // Try additional key pairs (for key rotation)
        for (KeyPair kp : additionalKeyPairs.keySet()) {
            try {
                return doDecrypt(kp.getPrivate(), ciphertext);
            } catch (Exception ignored) {
                // Try next
            }
        }

        throw new RuntimeException("Unable to decrypt with any available RSA private key");
    }

    private byte[] doDecrypt(Key key, byte[] ciphertext) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, key, OAEP_SHA256);
        return cipher.doFinal(ciphertext);
    }

    @Override
    public String getWrapAlgorithm() {
        return WRAP_ALGORITHM_SHA256;
    }

    @Override
    public String getMatDesc() {
        return matDesc;
    }

    // ==================== PEM Parsing Utilities ====================

    /**
     * Parses an RSA public key from an X.509 PEM string.
     */
    public static RSAPublicKey parsePublicKeyFromPem(String pem) {
        try {
            String adjusted = pem
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----BEGIN RSA PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replace("-----END RSA PUBLIC KEY-----", "")
                    .replaceAll("\\s+", "");

            byte[] buffer = Base64Utils.decodeString(adjusted);
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            X509EncodedKeySpec keySpec = new X509EncodedKeySpec(buffer);
            return (RSAPublicKey) keyFactory.generatePublic(keySpec);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse RSA public key from PEM: " + e.getMessage(), e);
        }
    }

    /**
     * Parses an RSA private key from a PKCS#8 PEM string.
     */
    public static RSAPrivateKey parsePrivateKeyFromPemPKCS8(String pem) {
        try {
            String adjusted = pem
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----BEGIN RSA PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replace("-----END RSA PRIVATE KEY-----", "")
                    .replaceAll("\\s+", "");

            byte[] buffer = Base64Utils.decodeString(adjusted);
            PKCS8EncodedKeySpec keySpec = new PKCS8EncodedKeySpec(buffer);
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            return (RSAPrivateKey) keyFactory.generatePrivate(keySpec);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse RSA private key from PKCS#8 PEM: " + e.getMessage(), e);
        }
    }

    /**
     * Parses an RSA private key from a PKCS#1 PEM string.
     * <p>
     * Requires Bouncy Castle provider.
     */
    public static RSAPrivateKey parsePrivateKeyFromPemPKCS1(String pem) {
        try {
            String adjusted = pem
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----BEGIN RSA PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replace("-----END RSA PRIVATE KEY-----", "")
                    .replaceAll("\\s+", "");

            CryptoRuntime.enableBouncyCastle();

            byte[] buffer = Base64Utils.decodeString(adjusted);
            RSAPrivateKeySpec keySpec = CryptoRuntime.convertPemPKCS1ToPrivateKey(buffer);
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            return (RSAPrivateKey) keyFactory.generatePrivate(keySpec);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse RSA private key from PKCS#1 PEM: " + e.getMessage(), e);
        }
    }
}
