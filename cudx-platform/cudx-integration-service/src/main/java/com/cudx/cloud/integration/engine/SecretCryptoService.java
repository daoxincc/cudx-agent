package com.cudx.cloud.integration.engine;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 外部系统敏感鉴权凭证加解密与脱敏服务（AES-256-GCM）。
 */
@Slf4j
@Component
public class SecretCryptoService {

    public static final String MASK_PLACEHOLDER = "******";

    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final Set<String> SECRET_KEYS = Set.of(
            "apiKey", "token", "password", "clientSecret"
    );

    private final SecretKeySpec keySpec;
    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();

    public SecretCryptoService(
            @Value("${cudx.integration.secret-key:cudx-integration-secret-key-2026-please-override}") String secretKey,
            ObjectMapper objectMapper
    ) {
        this.objectMapper = objectMapper;
        this.keySpec = deriveKey(secretKey);
    }

    /**
     * 加密鉴权配置 Map 为 Base64 密文。
     *
     * @param config 鉴权配置明文 Map
     * @return 密文字符串（空配置返回空串）
     */
    public String encryptConfig(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return "";
        }
        try {
            String json = objectMapper.writeValueAsString(config);
            // 生成随机 12 字节 GCM IV，并将 [IV || 密文+认证标签] 拼接后做 Base64 编码
            byte[] iv = new byte[GCM_IV_LENGTH];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(json.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception ex) {
            log.error("加密外部系统鉴权配置失败: reason={}", ex.getMessage(), ex);
            // 鉴权凭证加密失败
            throw BusinessException.of(IntegrationErrorCode.SECRET_ENCRYPT_FAILED);
        }
    }

    /**
     * 解密密文为鉴权配置 Map。
     *
     * @param cipherText Base64 密文
     * @return 解密后的配置 Map
     */
    public Map<String, Object> decryptConfig(String cipherText) {
        if (cipherText == null || cipherText.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            byte[] combined = Base64.getDecoder().decode(cipherText);
            if (combined.length <= GCM_IV_LENGTH) {
                return new LinkedHashMap<>();
            }
            byte[] iv = new byte[GCM_IV_LENGTH];
            byte[] encrypted = new byte[combined.length - GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);
            System.arraycopy(combined, GCM_IV_LENGTH, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = cipher.doFinal(encrypted);
            return objectMapper.readValue(
                    new String(plain, StandardCharsets.UTF_8),
                    new TypeReference<LinkedHashMap<String, Object>>() {}
            );
        } catch (Exception ex) {
            log.warn("解密外部系统鉴权配置失败: reason={}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 对返回给前端的鉴权配置进行敏感字段脱敏。
     *
     * @param raw 解密后的明文配置
     * @return 脱敏后的配置 Map
     */
    public Map<String, Object> maskConfig(Map<String, Object> raw) {
        Map<String, Object> masked = new LinkedHashMap<>();
        if (raw == null) {
            return masked;
        }
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (SECRET_KEYS.contains(key) && val != null && !String.valueOf(val).isBlank()) {
                masked.put(key, MASK_PLACEHOLDER);
            } else {
                masked.put(key, val);
            }
        }
        return masked;
    }

    /**
     * 更新鉴权配置时，对前端传回的脱敏占位符 {@code ******} 自动保留原有真实密钥。
     *
     * @param existing 旧的明文配置
     * @param incoming 前端提交的新配置
     * @return 合并后的明文配置
     */
    public Map<String, Object> mergeSecretFields(Map<String, Object> existing, Map<String, Object> incoming) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (incoming == null) {
            return merged;
        }
        for (Map.Entry<String, Object> entry : incoming.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (SECRET_KEYS.contains(key) && MASK_PLACEHOLDER.equals(val)) {
                if (existing == null || existing.get(key) == null || existing.get(key).toString().isBlank()
                        || MASK_PLACEHOLDER.equals(existing.get(key))) {
                    // 当前连接配置无法沿用原凭据，请重新填写鉴权凭据
                    throw BusinessException.of(IntegrationErrorCode.SECRET_REENTRY_REQUIRED);
                }
                merged.put(key, existing.get(key));
            } else {
                merged.put(key, val);
            }
        }
        return merged;
    }

    /**
     * 对出站请求头进行脱敏，防止日志落库泄露凭证与会话凭据。
     *
     * @param headers 原始请求头
     * @return 脱敏后的请求头副本
     */
    public Map<String, String> maskHeaders(Map<String, String> headers) {
        Map<String, String> masked = new LinkedHashMap<>();
        if (headers == null) {
            return masked;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String k = entry.getKey();
            String lower = k != null ? k.toLowerCase(Locale.ROOT) : "";
            if (isSensitiveName(lower)) {
                masked.put(k, MASK_PLACEHOLDER);
            } else {
                masked.put(k, entry.getValue());
            }
        }
        return masked;
    }

    /**
     * 对出站 URL 中的敏感 Query 参数（如 Query 模式 API Key、Token、Secret）执行脱敏，避免落入调用日志。
     *
     * @param rawUrl             原始完整 URL
     * @param extraSensitiveKeys 额外需要脱敏的参数名集合（可为 {@code null}）
     * @return 敏感查询参数已替换为 {@code ******} 的安全 URL
     */
    public String maskUrlQueryParams(String rawUrl, Set<String> extraSensitiveKeys) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        int qIdx = rawUrl.indexOf('?');
        if (qIdx < 0 || qIdx == rawUrl.length() - 1) {
            return rawUrl;
        }
        String prefix = rawUrl.substring(0, qIdx + 1);
        String query = rawUrl.substring(qIdx + 1);
        StringBuilder sb = new StringBuilder(prefix);
        String[] pairs = query.split("&");
        for (int i = 0; i < pairs.length; i++) {
            if (i > 0) {
                sb.append('&');
            }
            String pair = pairs[i];
            int eqIdx = pair.indexOf('=');
            if (eqIdx <= 0) {
                sb.append(pair);
                continue;
            }
            String key = pair.substring(0, eqIdx);
            String lower = key.toLowerCase(Locale.ROOT);
            boolean extraHit = extraSensitiveKeys != null
                    && extraSensitiveKeys.stream().anyMatch(s -> s != null && s.equalsIgnoreCase(key));
            if (extraHit || isSensitiveName(lower)) {
                sb.append(key).append('=').append(MASK_PLACEHOLDER);
            } else {
                sb.append(pair);
            }
        }
        return sb.toString();
    }

    /**
     * 判断请求头或查询参数名称（小写）是否包含敏感凭证关键词。
     *
     * @param lowerName 小写化后的字段名
     * @return 是否属于敏感凭证字段
     */
    private boolean isSensitiveName(String lowerName) {
        return lowerName.contains("authorization")
                || lowerName.contains("token")
                || lowerName.contains("secret")
                || lowerName.contains("api-key")
                || lowerName.contains("api_key")
                || lowerName.contains("apikey")
                || lowerName.contains("cookie")
                || lowerName.contains("password")
                || lowerName.contains("passwd")
                || lowerName.contains("credential")
                || lowerName.contains("session")
                || lowerName.contains("x-auth")
                || lowerName.contains("x-internal-sig");
    }

    /**
     * 使用 SHA-256 从原始主密钥字符串派生定长 256 位 AES 密钥。
     *
     * @param rawKey 配置的主密钥文本
     * @return AES-256 密钥规范
     */
    private SecretKeySpec deriveKey(String rawKey) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] keyBytes = sha256.digest(rawKey.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(keyBytes, "AES");
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to derive AES-256 key", ex);
        }
    }
}
