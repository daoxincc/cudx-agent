package com.cudx.cloud.integration.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部系统敏感鉴权凭证加解密与脱敏服务单元测试。
 */
class SecretCryptoServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SecretCryptoService cryptoService =
            new SecretCryptoService("unit-test-secret-key-2026", objectMapper);

    @Test
    @DisplayName("加密与解密鉴权配置应正确往返，空配置与损坏密文应安全兜底")
    void encryptAndDecryptConfig_roundTripAndFallbacks() {
        assertEquals("", cryptoService.encryptConfig(null));
        assertEquals("", cryptoService.encryptConfig(Map.of()));
        assertTrue(cryptoService.decryptConfig(null).isEmpty());
        assertTrue(cryptoService.decryptConfig("   ").isEmpty());
        assertTrue(cryptoService.decryptConfig("not-valid-base64!!!").isEmpty());
        assertTrue(cryptoService.decryptConfig("c2hvcnQ=").isEmpty());

        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("keyName", "X-API-Key");
        raw.put("apiKey", "sk-real-secret-123");
        raw.put("location", "HEADER");

        String cipher1 = cryptoService.encryptConfig(raw);
        String cipher2 = cryptoService.encryptConfig(raw);
        assertFalse(cipher1.isBlank());
        assertNotEquals(cipher1, cipher2, "随机 IV 应保证同明文密文不同");

        Map<String, Object> decrypted = cryptoService.decryptConfig(cipher1);
        assertEquals("X-API-Key", decrypted.get("keyName"));
        assertEquals("sk-real-secret-123", decrypted.get("apiKey"));

        SecretCryptoService otherKeyService = new SecretCryptoService("another-secret-key", objectMapper);
        assertTrue(otherKeyService.decryptConfig(cipher1).isEmpty(), "错误密钥解密失败应返回空 Map");
    }

    @Test
    @DisplayName("配置脱敏与更新合并应保留原密钥并仅对非空敏感字段掩码")
    void maskAndMergeSecretFields() {
        assertTrue(cryptoService.maskConfig(null).isEmpty());
        assertTrue(cryptoService.mergeSecretFields(Map.of("apiKey", "old"), null).isEmpty());

        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("username", "erp_user");
        raw.put("password", "secret-pass");
        raw.put("token", "   ");
        raw.put("clientSecret", "sec-999");

        Map<String, Object> masked = cryptoService.maskConfig(raw);
        assertEquals("erp_user", masked.get("username"));
        assertEquals(SecretCryptoService.MASK_PLACEHOLDER, masked.get("password"));
        assertEquals("   ", masked.get("token"));
        assertEquals(SecretCryptoService.MASK_PLACEHOLDER, masked.get("clientSecret"));

        Map<String, Object> incoming = new LinkedHashMap<>();
        incoming.put("username", "erp_user_v2");
        incoming.put("password", SecretCryptoService.MASK_PLACEHOLDER);
        incoming.put("clientSecret", "new-secret");

        Map<String, Object> merged = cryptoService.mergeSecretFields(raw, incoming);
        assertEquals("erp_user_v2", merged.get("username"));
        assertEquals("secret-pass", merged.get("password"));
        assertEquals("new-secret", merged.get("clientSecret"));
    }

    @Test
    @DisplayName("请求头与 URL 查询参数脱敏应处理空值、无参数、无等号片段及额外敏感键")
    void maskHeadersAndUrlEdgeCases() {
        assertTrue(cryptoService.maskHeaders(null).isEmpty());
        assertEquals("", cryptoService.maskUrlQueryParams(null, null));
        assertEquals("", cryptoService.maskUrlQueryParams("   ", null));
        assertEquals("https://api.example.com/v1/orders",
                cryptoService.maskUrlQueryParams("https://api.example.com/v1/orders", null));
        assertEquals("https://api.example.com/v1/orders?",
                cryptoService.maskUrlQueryParams("https://api.example.com/v1/orders?", null));

        String masked = cryptoService.maskUrlQueryParams(
                "https://api.example.com/v1/orders?flag&passwd=123&credential=abc&customKey=xyz&page=1",
                Set.of("customKey")
        );
        assertTrue(masked.contains("flag&"));
        assertTrue(masked.contains("passwd=******"));
        assertTrue(masked.contains("credential=******"));
        assertTrue(masked.contains("customKey=******"));
        assertTrue(masked.contains("page=1"));
    }
}
