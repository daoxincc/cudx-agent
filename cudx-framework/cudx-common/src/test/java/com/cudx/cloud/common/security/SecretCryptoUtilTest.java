package com.cudx.cloud.common.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SecretCryptoUtil} 静态加解密单元测试。
 */
class SecretCryptoUtilTest {

    private static final String MASTER_KEY = "unit-test-master-secret-key-2026";

    @Test
    void shouldEncryptAndDecryptRoundTripWithRandomIv() {
        String plain = "sk-live-test-1234567890abcdef";
        String enc1 = SecretCryptoUtil.encrypt(plain, MASTER_KEY);
        String enc2 = SecretCryptoUtil.encrypt(plain, MASTER_KEY);

        assertTrue(SecretCryptoUtil.isEncrypted(enc1));
        assertNotEquals(plain, enc1);
        assertNotEquals(enc1, enc2);
        assertEquals(plain, SecretCryptoUtil.decrypt(enc1, MASTER_KEY));
        assertEquals(plain, SecretCryptoUtil.decrypt(enc2, MASTER_KEY));
    }

    @Test
    void shouldNotDoubleEncryptAlreadyEncryptedCiphertext() {
        String enc = SecretCryptoUtil.encrypt("my-api-key", MASTER_KEY);
        assertEquals(enc, SecretCryptoUtil.encrypt(enc, MASTER_KEY));
    }

    @Test
    void shouldPassThroughLegacyPlaintextOnDecrypt() {
        String legacy = "sk-legacy-plain-key";
        assertFalse(SecretCryptoUtil.isEncrypted(legacy));
        assertEquals(legacy, SecretCryptoUtil.decrypt(legacy, MASTER_KEY));
    }

    @Test
    void shouldFailDecryptWithWrongKey() {
        String enc = SecretCryptoUtil.encrypt("top-secret", MASTER_KEY);
        assertThrows(IllegalStateException.class, () -> SecretCryptoUtil.decrypt(enc, "wrong-master-key"));
    }
}
