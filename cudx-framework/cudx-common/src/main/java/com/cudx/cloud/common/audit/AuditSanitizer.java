package com.cudx.cloud.common.audit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 审计数据敏感字段自动脱敏器：
 * 落库前递归过滤/掩码密码、API Key、Token、密钥、手机号等敏感字段，防止审计表成为数据泄露源。
 */
public final class AuditSanitizer {

    public static final String REDACTED = "***REDACTED***";

    private static final Set<String> SECRET_KEYWORDS = Set.of(
            "password", "passwd", "pwd", "secret", "apikey", "api_key",
            "token", "authorization", "privatekey", "private_key", "credential"
    );

    private static final Set<String> PHONE_KEYWORDS = Set.of(
            "phone", "mobile", "tel", "telephone"
    );

    private static final Set<String> EMAIL_KEYWORDS = Set.of(
            "email", "mail"
    );

    private AuditSanitizer() {}

    /**
     * 对 Map 中的敏感字段递归执行脱敏处理。
     *
     * @param source 原始键值数据
     * @return 脱敏后的新 Map，入参为 {@code null} 时返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> sanitizeMap(Map<String, Object> source) {
        if (source == null) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            result.put(key, sanitizeValue(key, val));
        }
        return result;
    }

    /**
     * 按字段名与值类型递归脱敏单个字段值。
     *
     * @param key   字段名
     * @param value 字段原始值
     * @return 脱敏后的字段值
     */
    @SuppressWarnings("unchecked")
    private static Object sanitizeValue(String key, Object value) {
        if (value == null) {
            return null;
        }
        String normalizedKey = key == null ? "" : key.toLowerCase(Locale.ROOT).replace("-", "_");

        if (isSecretField(normalizedKey)) {
            return REDACTED;
        }
        if (value instanceof Map<?, ?> map) {
            return sanitizeMap((Map<String, Object>) map);
        }
        if (value instanceof List<?> list) {
            List<Object> sanitizedList = new ArrayList<>(list.size());
            for (Object item : list) {
                sanitizedList.add(sanitizeValue(key, item));
            }
            return sanitizedList;
        }
        if (value instanceof String str) {
            if (isPhoneField(normalizedKey)) {
                return maskPhone(str);
            }
            if (isEmailField(normalizedKey)) {
                return maskEmail(str);
            }
            return str;
        }
        return value;
    }

    /**
     * 判断归一化后的字段名是否属于密钥/密码类敏感字段。
     *
     * @param normalizedKey 归一化字段名
     * @return 属于密钥类敏感字段返回 {@code true}
     */
    private static boolean isSecretField(String normalizedKey) {
        for (String kw : SECRET_KEYWORDS) {
            if (normalizedKey.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断归一化后的字段名是否属于手机号/电话类字段。
     *
     * @param normalizedKey 归一化字段名
     * @return 属于手机号类字段返回 {@code true}
     */
    private static boolean isPhoneField(String normalizedKey) {
        for (String kw : PHONE_KEYWORDS) {
            if (normalizedKey.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断归一化后的字段名是否属于邮箱类字段。
     *
     * @param normalizedKey 归一化字段名
     * @return 属于邮箱类字段返回 {@code true}
     */
    private static boolean isEmailField(String normalizedKey) {
        for (String kw : EMAIL_KEYWORDS) {
            if (normalizedKey.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 对手机号进行掩码脱敏（保留前 3 位与后 4 位）。
     *
     * @param phone 原始手机号
     * @return 脱敏后的手机号
     */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return phone;
        }
        String trimmed = phone.trim();
        if (trimmed.length() < 7) {
            return "***";
        }
        return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    /**
     * 对邮箱地址进行掩码脱敏（保留首字符与域名部分）。
     *
     * @param email 原始邮箱地址
     * @return 脱敏后的邮箱地址
     */
    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return email;
        }
        int atIdx = email.indexOf('@');
        if (atIdx <= 1) {
            return "***" + (atIdx >= 0 ? email.substring(atIdx) : "");
        }
        return email.charAt(0) + "***" + email.substring(atIdx);
    }

    /**
     * 按最大长度截断长文本并附加截断标记。
     *
     * @param text      原始文本
     * @param maxLength 允许保留的最大字符数
     * @return 截断后的文本
     */
    public static String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "...(truncated)";
    }
}
