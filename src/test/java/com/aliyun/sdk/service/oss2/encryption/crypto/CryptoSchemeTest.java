package com.aliyun.sdk.service.oss2.encryption.crypto;

import com.aliyun.sdk.service.oss2.encryption.CryptoTestUtils;
import org.junit.Assert;
import org.junit.Test;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class CryptoSchemeTest {
    @Test
    public void testAes256GcmKnownAnswer() throws Exception {
        CryptoScheme scheme = CryptoScheme.fromCEKAlgo("AES/GCM/NoPadding");
        SecretKey cek = new SecretKeySpec(new byte[32], "AES");
        byte[] plaintext = new byte[16];
        byte[] iv = new byte[12];
        String hex = "cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919";
        byte[] expected = new byte[hex.length() / 2];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }

        assertArrayEquals(expected, scheme.createCryptoCipher(cek, iv, Cipher.ENCRYPT_MODE, null).doFinal(plaintext));
        assertArrayEquals(plaintext, scheme.createCryptoCipher(cek, iv, Cipher.DECRYPT_MODE, null).doFinal(expected));
    }

    @Test
    public void testAdjustIvNormal() {
        try {
            byte[] iv = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
            CryptoScheme cryptScheme = CryptoScheme.AES_CTR;
            byte[] adjustIV = cryptScheme.adjustIV(iv, 16);
            Assert.assertEquals(iv[15] + 1, adjustIV[15]);
        } catch (Exception e) {
            Assert.fail(e.getMessage());
        }
    }

    @Test
    public void testAdjustIvUnnormal() {
        try {
            byte[] iv = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17};
            CryptoScheme cryptScheme = CryptoScheme.AES_CTR;
            byte[] adjustIV = cryptScheme.adjustIV(iv, 16);
            Assert.fail("IV length should be 16.");
        } catch (UnsupportedOperationException e) {
            // Expected exception.
        }

        try {
            byte[] iv = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
            CryptoScheme cryptScheme = CryptoScheme.AES_CTR;
            cryptScheme.adjustIV(iv, 17);
            Assert.fail("start pos should allgned with 16 bytes.");
        } catch (IllegalArgumentException e) {
            // Expected exception.
        }
    }

    @Test
    public void testIncrementBlocks() {
        try {
            byte[] iv = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 0, 0x01, 0x02, 0x03, 0x04};
            byte[] retIV = CryptoScheme.incrementBlocks(iv, 0X1122334400000000L);
            byte[] expectedIV = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 0x11, 0x22, 0x33, 0x44, 0x01, 0x02, 0x03, 0x04};
            assertArrayEquals(retIV, expectedIV);
        } catch (Exception e) {
            Assert.fail(e.getMessage());
        }
    }

    @Test
    public void testIncrementBlocksUnnormal() {
        try {
            byte[] iv = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 0, 0x01, 0x02, 0x03, 0x04, 0x05};
            CryptoScheme.incrementBlocks(iv, 0X1122334400000000L);
            Assert.fail("iv array is not 16-bytes.");
        } catch (IllegalArgumentException e) {
            // Expected exception.
        }

        try {
            byte[] iv = null;
            CryptoScheme.incrementBlocks(iv, 0X1122334400000000L);
            Assert.fail("iv should not be null.");
        } catch (IllegalArgumentException e) {
            // Expected exception.
        }
    }

    @Test
    public void testGetSchemeFromCEKAlgo() {
        try {
            CryptoScheme scheme = CryptoScheme.fromCEKAlgo("AES/CTR/NoPadding");
            assertEquals(scheme.getContentCipherAlgorithm(), CryptoScheme.AES_CTR.getContentCipherAlgorithm());
        } catch (Exception e) {
            Assert.fail(e.getMessage());
        }

        try {
            CryptoScheme scheme = CryptoScheme.fromCEKAlgo("illegal-algo");
            Assert.fail("get crypto scheme from illeagel algoritm name get should be failed.");
        } catch (UnsupportedOperationException e) {
            // Expected exception.
        }
    }

    @Test
    public void testCreateCipherUnnormal() {
        try {
            SecretKey cek = null;
            byte[] iv = CryptoTestUtils.generateIV();
            CryptoCipher cryptoCipher = CryptoScheme.AES_CTR.createCryptoCipher(cek, iv, Cipher.ENCRYPT_MODE, null);
        } catch (Exception e) {
            // Expected exception.
        }
    }

}