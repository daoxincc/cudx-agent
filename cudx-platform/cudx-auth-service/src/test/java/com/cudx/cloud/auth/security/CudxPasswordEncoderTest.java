package com.cudx.cloud.auth.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CudxPasswordEncoder} PBKDF2 / BCrypt / noop 密码编码与校验单元测试。
 */
class CudxPasswordEncoderTest {

    private final CudxPasswordEncoder encoder = new CudxPasswordEncoder();

    @Test
    @DisplayName("默认使用 PBKDF2WithHmacSHA256 哈希，随机盐使同明文密文不同且可正确校验")
    void encodeAndMatches_pbkdf2Format() {
        String h1 = encoder.encode("Admin@2026");
        String h2 = encoder.encode("Admin@2026");

        assertTrue(h1.startsWith("pbkdf2$"));
        assertNotEquals(h1, h2);
        assertTrue(encoder.matches("Admin@2026", h1));
        assertTrue(encoder.matches("Admin@2026", h2));
        assertFalse(encoder.matches("WrongPass", h1));
    }

    @Test
    @DisplayName("兼容 {noop}、{bcrypt} 与原生 BCrypt 哈希格式")
    void matches_supportsNoopAndBcrypt() {
        assertTrue(encoder.matches("secret-1", "{noop}secret-1"));
        assertFalse(encoder.matches("secret-2", "{noop}secret-1"));

        String rawBcrypt = new BCryptPasswordEncoder().encode("client-secret");
        assertTrue(encoder.matches("client-secret", "{bcrypt}" + rawBcrypt));
        assertTrue(encoder.matches("client-secret", rawBcrypt));
        assertFalse(encoder.matches("wrong-secret", rawBcrypt));
    }

    @Test
    @DisplayName("空值或未知格式密文一律返回 false（Fail-Closed）")
    void matches_rejectsBlankOrUnknownFormat() {
        assertFalse(encoder.matches(null, "pbkdf2$100$aa$bb"));
        assertFalse(encoder.matches("123456", null));
        assertFalse(encoder.matches("123456", "   "));
        assertFalse(encoder.matches("123456", "plaintext-without-prefix"));
    }
}
