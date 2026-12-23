package com.aliyun.sdk.service.oss2.encryption;

/**
 * Content encryption algorithms supported by client-side envelope encryption.
 */
public enum ContentEncryptionAlgorithm {
    /** AES-256-CTR without authentication. */
    AES_CTR,
    /** AES-256-GCM with a 128-bit authentication tag and no key commitment. */
    AES_GCM,
    /** AES-256-GCM with HKDF-SHA-512 key commitment. Rejects objects without key commitment. */
    AES_GCM_WITH_KEY_COMMITMENT;

    boolean isGcm() {
        return this == AES_GCM || this == AES_GCM_WITH_KEY_COMMITMENT;
    }
}