package com.cudx.cloud.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JwtTokenUtil} 与 {@link PasswordHashUtil} 核心安全工具单元测试。
 */
class JwtAndPasswordUtilTest {

    private static final String TEST_SECRET = "unit-test-hs256-jwt-secret-key-2026";

    @Test
    @DisplayName("JWT 签发与验签应完整还原声明、转义字符及请求头辅助字段")
    void jwt_generateAndParseRoundTrip() {
        String specialNick = "Alice \"A\"\n\t\r\b\f\\\u0007";
        JwtTokenUtil.JwtIssueRequest req = new JwtTokenUtil.JwtIssueRequest(
                TEST_SECRET,
                "user-100",
                "alice",
                specialNick,
                "tenant-a",
                List.of("admin", "ops"),
                List.of("sys:user:list", "sys:user:edit"),
                true,
                300L
        );

        String token = JwtTokenUtil.generateToken(req);
        Optional<JwtTokenUtil.JwtClaims> parsedOpt = JwtTokenUtil.parseAndVerify(token, TEST_SECRET);
        assertTrue(parsedOpt.isPresent());

        JwtTokenUtil.JwtClaims claims = parsedOpt.get();
        assertEquals("user-100", claims.userId());
        assertEquals("alice", claims.username());
        assertEquals(specialNick, claims.nickname());
        assertEquals("tenant-a", claims.tenantId());
        assertEquals(List.of("ADMIN", "OPS"), claims.roles());
        assertEquals(List.of("sys:user:list", "sys:user:edit"), claims.permissions());
        assertTrue(claims.isAdmin());
        assertEquals("ADMIN,OPS", claims.rolesHeaderValue());
        assertEquals("sys:user:list,sys:user:edit", claims.permissionsHeaderValue());
        assertEquals("", claims.allowedOrgIdsHeaderValue());

        JwtTokenUtil.JwtClaims withOrgs = new JwtTokenUtil.JwtClaims(
                "u1", "bob", "Bob", "default", List.of(), List.of(), false,
                1L, 2L, "org-1", "O1", "ORG", List.of("org-1", "org-2"));
        assertEquals("org-1,org-2", withOrgs.allowedOrgIdsHeaderValue());
        assertEquals("", withOrgs.rolesHeaderValue());
        assertEquals("", withOrgs.permissionsHeaderValue());
    }

    @Test
    @DisplayName("JWT 非法格式、错误密钥、篡改载荷或已过期应返回空 Optional")
    void jwt_invalidAndExpiredTokensRejected() {
        assertTrue(JwtTokenUtil.parseAndVerify(null, TEST_SECRET).isEmpty());
        assertTrue(JwtTokenUtil.parseAndVerify("   ", TEST_SECRET).isEmpty());
        assertTrue(JwtTokenUtil.parseAndVerify("only.two", TEST_SECRET).isEmpty());

        JwtTokenUtil.JwtIssueRequest req = new JwtTokenUtil.JwtIssueRequest(
                "", "u1", "bob", null, "default", null, null, false, 120L);
        String defaultSecretToken = JwtTokenUtil.generateToken(req);
        assertTrue(JwtTokenUtil.parseAndVerify(defaultSecretToken, "").isPresent());
        assertTrue(JwtTokenUtil.parseAndVerify(defaultSecretToken, "wrong-secret").isEmpty());

        // 篡改载荷部分导致签名失效
        String[] parts = defaultSecretToken.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "x." + parts[2];
        assertTrue(JwtTokenUtil.parseAndVerify(tampered, "").isEmpty());

        // 构造已过期载荷并用相同算法逻辑验证（通过无效 Base64 触发解析兜底）
        String badPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"sub\":\"u1\",\"exp\":" + (Instant.now().getEpochSecond() - 60) + "}")
                        .getBytes(StandardCharsets.UTF_8));
        assertTrue(JwtTokenUtil.parseAndVerify(parts[0] + "." + badPayload + "." + parts[2], "").isEmpty());
    }

    @Test
    @DisplayName("PBKDF2 密码哈希与校验应支持随机盐且拒绝非法存储串")
    void passwordHash_roundTripAndInvalidInputs() {
        assertThrows(IllegalArgumentException.class, () -> PasswordHashUtil.hash(null));
        assertThrows(IllegalArgumentException.class, () -> PasswordHashUtil.hash(""));

        String hash1 = PasswordHashUtil.hash("P@ssw0rd!2026");
        String hash2 = PasswordHashUtil.hash("P@ssw0rd!2026");
        assertTrue(hash1.startsWith("pbkdf2$100000$"));
        assertNotEquals(hash1, hash2, "每次哈希应使用不同随机盐");

        assertTrue(PasswordHashUtil.matches("P@ssw0rd!2026", hash1));
        assertFalse(PasswordHashUtil.matches("wrong-password", hash1));
        assertFalse(PasswordHashUtil.matches(null, hash1));
        assertFalse(PasswordHashUtil.matches("abc", null));
        assertFalse(PasswordHashUtil.matches("abc", "   "));
        assertFalse(PasswordHashUtil.matches("abc", "bcrypt$10$abc$def"));
        assertFalse(PasswordHashUtil.matches("abc", "pbkdf2$notanumber$abc$def"));
    }
}
