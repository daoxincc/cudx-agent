package com.cudx.cloud.runtime.trace;

import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.runtime.constant.TraceConstants;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Trace 负载脱敏与大字段截断工具。
 * <p>
 * 防止敏感凭据（API Key / Bearer Token / 密码）与超大 Prompt/工具返回值污染观测表或拖慢写入。
 */
public final class TracePayloadSanitizer {

    /** 长度受限正则，避免 ReDoS，匹配常见 Bearer / sk- 密钥片段 */
    private static final Pattern BEARER_PATTERN = Pattern.compile(
            "(?i)(Bearer\\s+)[A-Za-z0-9._\\-]{8,256}");
    private static final Pattern SK_KEY_PATTERN = Pattern.compile(
            "\\bsk-[A-Za-z0-9_\\-]{12,128}\\b");

    /** 私有构造器，禁止外部实例化工具类。 */
    private TracePayloadSanitizer() {
    }

    /**
     * 截断并脱敏普通文本（如用户输入/输出摘要）。
     *
     * @param raw       原始文本
     * @param maxLength 最大保留长度
     * @return 处理后的安全文本
     */
    public static String sanitizeText(String raw, int maxLength) {
        if (raw == null) {
            return null;
        }
        String masked = maskSecretsInString(raw);
        if (maxLength <= 0 || masked.length() <= maxLength) {
            return masked;
        }
        int keep = Math.max(0, maxLength - TraceConstants.TRUNCATED_SUFFIX.length());
        return masked.substring(0, keep) + TraceConstants.TRUNCATED_SUFFIX;
    }

    /**
     * 递归脱敏并截断结构化负载，返回 JSON 字符串。
     *
     * @param payload      任意 Map / List / 文本对象
     * @param objectMapper Spring 注入的 Jackson 3 ObjectMapper
     * @return 安全 JSON 字符串（空时返回 {@code "{}"}）
     */
    public static String toSafeJson(Object payload, ObjectMapper objectMapper) {
        if (payload == null) {
            return "{}";
        }
        Object sanitized = sanitizeObject(payload, 0);
        String json = JsonSupport.toJson(objectMapper, sanitized, "{}");
        return json != null && !json.isBlank() ? json : "{}";
    }

    /**
     * 递归脱敏并截断任意对象。
     */
    @SuppressWarnings("unchecked")
    public static Object sanitizeObject(Object value, int depth) {
        if (value == null) {
            return null;
        }
        if (depth >= TraceConstants.MAX_SANITIZE_DEPTH) {
            return sanitizeText(String.valueOf(value), TraceConstants.MAX_PREVIEW_LENGTH);
        }
        if (value instanceof String str) {
            return sanitizeText(str, TraceConstants.MAX_TEXT_LENGTH);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() != null ? String.valueOf(entry.getKey()) : "null";
                if (isSensitiveKey(key)) {
                    result.put(key, TraceConstants.REDACTED_MASK);
                } else {
                    result.put(key, sanitizeObject(entry.getValue(), depth + 1));
                }
            }
            return result;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> list = new ArrayList<>();
            int count = 0;
            for (Object item : iterable) {
                if (count >= 50) {
                    list.add("... [more items truncated]");
                    break;
                }
                list.add(sanitizeObject(item, depth + 1));
                count++;
            }
            return list;
        }
        return value;
    }

    /**
     * 判断属性键名是否命中敏感字段关键词。
     *
     * @param key 属性键名
     * @return 命中敏感关键词时返回 {@code true}
     */
    private static boolean isSensitiveKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (String token : TraceConstants.SENSITIVE_KEY_TOKENS) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 对字符串中的 Bearer 凭据及 sk- 密钥片段执行正则掩码脱敏。
     *
     * @param input 原始字符串
     * @return 脱敏后的字符串
     */
    private static String maskSecretsInString(String input) {
        if (input.isEmpty()) {
            return input;
        }
        String step1 = BEARER_PATTERN.matcher(input).replaceAll("$1" + TraceConstants.REDACTED_MASK);
        return SK_KEY_PATTERN.matcher(step1).replaceAll(TraceConstants.REDACTED_MASK);
    }
}
