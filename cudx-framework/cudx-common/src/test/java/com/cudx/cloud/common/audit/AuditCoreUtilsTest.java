package com.cudx.cloud.common.audit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审计脱敏、字段 Diff、哈希链与 SQL 采集上下文单元测试。
 */
class AuditCoreUtilsTest {

    @AfterEach
    void tearDown() {
        AuditSanitizer.configure(
                AuditSanitizer.DEFAULT_SECRET_KEYWORDS,
                AuditSanitizer.DEFAULT_PHONE_KEYWORDS,
                AuditSanitizer.DEFAULT_EMAIL_KEYWORDS
        );
        while (AuditSqlCaptureContext.current() != null) {
            AuditSqlCaptureContext.pop();
        }
    }

    @Test
    @DisplayName("AuditSanitizer 应递归脱敏密码、手机号、邮箱并支持动态配置与文本截断")
    void auditSanitizer_recursiveMaskConfigureAndTruncate() {
        assertNull(AuditSanitizer.sanitizeMap(null));
        assertNull(AuditSanitizer.sanitizeFieldValue("password", null));

        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("api-key", "sk-123");
        nested.put("phone", "13812345678");
        nested.put("email", "alice@example.com");

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("password", "secret");
        source.put("nested", nested);
        source.put("mobileList", List.of("13900001111", "12345"));
        source.put("count", 42);

        Map<String, Object> sanitized = AuditSanitizer.sanitizeMap(source);
        assertEquals(AuditSanitizer.REDACTED, sanitized.get("password"));
        assertEquals(42, sanitized.get("count"));

        @SuppressWarnings("unchecked")
        Map<String, Object> sanitizedNested = (Map<String, Object>) sanitized.get("nested");
        assertEquals(AuditSanitizer.REDACTED, sanitizedNested.get("api-key"));
        assertEquals("138****5678", sanitizedNested.get("phone"));
        assertEquals("a***@example.com", sanitizedNested.get("email"));

        @SuppressWarnings("unchecked")
        List<Object> mobiles = (List<Object>) sanitized.get("mobileList");
        assertEquals("139****1111", mobiles.get(0));
        assertEquals("***", mobiles.get(1));

        assertEquals("***@a.com", AuditSanitizer.maskEmail("a@a.com"));
        assertEquals("***", AuditSanitizer.maskEmail("invalid"));
        assertEquals("", AuditSanitizer.maskEmail(""));
        assertNull(AuditSanitizer.maskPhone(null));

        assertEquals("short", AuditSanitizer.truncate("short", 10));
        assertEquals("12345...(truncated)", AuditSanitizer.truncate("123456789", 5));
        assertNull(AuditSanitizer.truncate(null, 5));

        AuditSanitizer.configure(List.of("custom-secret"), List.of("cell"), List.of("contact"));
        assertEquals(AuditSanitizer.REDACTED, AuditSanitizer.sanitizeFieldValue("custom_secret", "val"));
        assertEquals("138****5678", AuditSanitizer.sanitizeFieldValue("cell", "13812345678"));
        assertEquals("b***@corp.cn", AuditSanitizer.sanitizeFieldValue("contact", "bob@corp.cn"));
    }

    @Test
    @DisplayName("AuditDiffUtil 应准确识别 ADDED、REMOVED 与 MODIFIED 变更")
    void auditDiffUtil_detectsAllChangeTypes() {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("name", "old");
        before.put("removedKey", "bye");
        before.put("same", 1);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("name", "new");
        after.put("addedKey", "hi");
        after.put("same", 1);

        List<AuditDiffUtil.FieldDiff> diffs = AuditDiffUtil.diff(before, after);
        assertEquals(3, diffs.size());
        assertTrue(diffs.stream().anyMatch(d -> "name".equals(d.field()) && "MODIFIED".equals(d.changeType())));
        assertTrue(diffs.stream().anyMatch(d -> "removedKey".equals(d.field()) && "REMOVED".equals(d.changeType())));
        assertTrue(diffs.stream().anyMatch(d -> "addedKey".equals(d.field()) && "ADDED".equals(d.changeType())));
        assertTrue(AuditDiffUtil.diff(null, null).isEmpty());
    }

    @Test
    @DisplayName("AuditHashUtil 应基于创世哈希生成确定性 64 位 SHA-256 哈希链")
    void auditHashUtil_computesDeterministicChain() {
        String h1 = AuditHashUtil.computeChainHash(null, "t1", "CREATE", null);
        String h1Again = AuditHashUtil.computeChainHash("", "t1", "CREATE", "");
        assertEquals(64, h1.length());
        assertEquals(h1, h1Again);

        String h2 = AuditHashUtil.computeChainHash(h1, "t1", "UPDATE", "id-1");
        assertEquals(64, h2.length());
        assertNotEquals(h1, h2);
    }

    @Test
    @DisplayName("AuditSqlCaptureContext 应支持嵌套栈帧、动态元数据修改、跳过与 ThreadLocal 清理")
    void auditSqlCaptureContext_nestedStackAndSkip() {
        assertFalse(AuditSqlCaptureContext.isActive());
        AuditSqlCaptureContext.pop();

        AuditSqlCaptureContext.CaptureSession outer = AuditSqlCaptureContext.push("outer-reason", true);
        assertTrue(AuditSqlCaptureContext.isActive());
        assertTrue(outer.isSnapshot());

        AuditSqlCaptureContext.setReason("updated-reason");
        AuditSqlCaptureContext.setTicketNo("TK-100");
        AuditSqlCaptureContext.addChange(new AuditSqlCaptureContext.CapturedSqlChange(
                "sys_user", "UPDATE", "u1", "UPDATE sys_user SET status=1", 1, Map.of(), Map.of()));
        assertEquals("updated-reason", outer.getReason());
        assertEquals("TK-100", outer.getTicketNo());
        assertEquals(1, outer.getChanges().size());

        AuditSqlCaptureContext.CaptureSession inner = AuditSqlCaptureContext.push("inner", false);
        AuditSqlCaptureContext.skip();
        assertFalse(AuditSqlCaptureContext.isActive());
        AuditSqlCaptureContext.addChange(new AuditSqlCaptureContext.CapturedSqlChange(
                "sys_role", "DELETE", "r1", "DELETE FROM sys_role", 1, Map.of(), Map.of()));
        assertTrue(inner.getChanges().isEmpty());

        AuditSqlCaptureContext.pop();
        assertTrue(AuditSqlCaptureContext.isActive());
        assertEquals(outer, AuditSqlCaptureContext.current());

        AuditSqlCaptureContext.pop();
        assertNull(AuditSqlCaptureContext.current());
        assertFalse(AuditSqlCaptureContext.isActive());
    }
}
