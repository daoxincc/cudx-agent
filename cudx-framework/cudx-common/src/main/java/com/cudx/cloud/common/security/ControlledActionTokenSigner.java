package com.cudx.cloud.common.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 受控写动作一次性执行凭据 HMAC-SHA256 签发与验签工具（Wave 1 G1）。
 * <p>
 * 凭据严格绑定 {@code (tenantId, actionId, endpointCode, paramsHash, expiresAtEpochSec)}，
 * 由工作流受控动作执行器签发，由外部集成服务在发送真实出站请求前（{@code executeAndLog}）统一校验，
 * 杜绝调试、重放、参数篡改或跨端点复用凭据绕过审批执行外部写入。
 */
public final class ControlledActionTokenSigner {

    /** 传递受控动作 ID 的内部请求头名 */
    public static final String HEADER_ACTION_ID = "X-Controlled-Action-Id";
    /** 传递受控动作 HMAC 执行凭据的内部请求头名 */
    public static final String HEADER_ACTION_TOKEN = "X-Controlled-Action-Token";
    /** 传递规范化参数 SHA-256 摘要的内部请求头名 */
    public static final String HEADER_PARAMS_HASH = "X-Controlled-Action-Params-Hash";
    /** 传递凭据过期时间（Epoch 秒）的内部请求头名 */
    public static final String HEADER_EXPIRES_AT = "X-Controlled-Action-Expires-At";

    private static final String HMAC_ALG = "HmacSHA256";

    /** 私有构造器，禁止外部实例化 */
    private ControlledActionTokenSigner() {
    }

    /**
     * 凭据绑定要素。
     *
     * @param tenantId          租户 ID
     * @param actionId          受控动作 ID
     * @param endpointCode      目标集成端点编码
     * @param paramsHash        规范化请求参数 SHA-256 十六进制摘要
     * @param expiresAtEpochSec 凭据失效时间戳（Epoch 秒）
     */
    public record TokenPayload(
            String tenantId,
            String actionId,
            String endpointCode,
            String paramsHash,
            long expiresAtEpochSec
    ) {
    }

    /**
     * 使用共享密钥签发受控动作执行凭据。
     *
     * @param secret  共享 HMAC 密钥
     * @param payload 绑定要素
     * @return URL-Safe Base64 编码的 HMAC-SHA256 签名
     */
    public static String sign(String secret, TokenPayload payload) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("Controlled action HMAC secret must not be blank");
        }
        Objects.requireNonNull(payload, "payload must not be null");
        String canonical = canonicalString(payload);
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALG));
            byte[] digest = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign controlled action token", ex);
        }
    }

    /**
     * 校验受控动作执行凭据的签名合法性、绑定一致性与有效期。
     *
     * @param secret        共享 HMAC 密钥
     * @param payload       当前请求的绑定要素
     * @param providedToken 请求头携带的签名
     * @param nowEpochSec   当前 Epoch 秒
     * @return 校验通过返回 {@code true}
     */
    public static boolean verify(String secret, TokenPayload payload, String providedToken, long nowEpochSec) {
        if (secret == null || secret.isBlank() || payload == null
                || providedToken == null || providedToken.isBlank()) {
            return false;
        }
        if (payload.actionId() == null || payload.actionId().isBlank()
                || payload.endpointCode() == null || payload.endpointCode().isBlank()
                || payload.paramsHash() == null || payload.paramsHash().isBlank()) {
            return false;
        }
        if (payload.expiresAtEpochSec() < nowEpochSec) {
            return false;
        }
        String expected = sign(secret, payload);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedToken.trim().getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * 计算字符串（如规范化 JSON 参数）的 SHA-256 十六进制摘要。
     *
     * @param normalizedJson 规范化 JSON 字符串
     * @return 小写 64 位十六进制摘要
     */
    public static String sha256Hex(String normalizedJson) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest((normalizedJson != null ? normalizedJson : "").getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * 递归规范化参数对象（将任意 Map 按键字典序转为 TreeMap），确保跨服务 JSON 序列化摘要一致。
     *
     * @param value 原始参数对象
     * @return 键有序的规范化对象
     */
    public static Object canonicalizeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    sorted.put(String.valueOf(entry.getKey()), canonicalizeValue(entry.getValue()));
                }
            }
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> normalized = new ArrayList<>(list.size());
            for (Object item : list) {
                normalized.add(canonicalizeValue(item));
            }
            return normalized;
        }
        return value;
    }

    /**
     * 使用当前系统时钟校验凭据。
     */
    public static boolean verifyNow(String secret, TokenPayload payload, String providedToken) {
        return verify(secret, payload, providedToken, Instant.now().getEpochSecond());
    }

    /**
     * 将凭据绑定要素按固定顺序拼接为规范化待签名原文。
     *
     * @param p 凭据绑定要素
     * @return 竖线分隔的规范化签名串
     */
    private static String canonicalString(TokenPayload p) {
        return (p.tenantId() != null ? p.tenantId().trim() : "") + "|"
                + (p.actionId() != null ? p.actionId().trim() : "") + "|"
                + (p.endpointCode() != null ? p.endpointCode().trim() : "") + "|"
                + (p.paramsHash() != null ? p.paramsHash().trim() : "") + "|"
                + p.expiresAtEpochSec();
    }
}
