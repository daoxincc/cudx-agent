package com.cudx.cloud.common.security;

import org.springframework.http.HttpHeaders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.function.Function;

/**
 * 服务间可信身份请求头 HMAC-SHA256 签名与验签器。
 * <p>
 * 防止绕过网关直连内部微服务或通过 SSRF 伪造 {@code X-User-Admin} / {@code X-Tenant-Id} 等身份头。
 */
public class InternalAuthSigner {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final char FIELD_SEPARATOR = '\n';

    private final boolean enabled;
    private final byte[] secretBytes;
    private final long maxClockSkewSeconds;
    private final Clock clock;

    /**
     * 基于配置属性构造默认系统时钟签名器。
     *
     * @param properties 内部签名配置属性
     */
    public InternalAuthSigner(InternalAuthProperties properties) {
        this(
                properties != null && properties.isEnabled(),
                resolveSecret(properties),
                properties != null && properties.getMaxClockSkewSeconds() > 0
                        ? properties.getMaxClockSkewSeconds()
                        : 300L,
                Clock.systemUTC()
        );
    }

    /**
     * 完整构造方法（便于单元测试注入可控时钟）。
     *
     * @param enabled             是否启用签名校验
     * @param secret              HMAC 密钥
     * @param maxClockSkewSeconds 最大允许时钟偏移秒数
     * @param clock               时钟实例
     */
    public InternalAuthSigner(boolean enabled, String secret, long maxClockSkewSeconds, Clock clock) {
        this.enabled = enabled;
        String effectiveSecret = (secret == null || secret.isBlank())
                ? AuthHeaderConstants.DEFAULT_INTERNAL_AUTH_SECRET
                : secret.trim();
        this.secretBytes = effectiveSecret.getBytes(StandardCharsets.UTF_8);
        this.maxClockSkewSeconds = maxClockSkewSeconds > 0 ? maxClockSkewSeconds : 300L;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * 创建默认启用的签名器（使用环境变量 {@code CUDX_INTERNAL_AUTH_SECRET} 或默认密钥）。
     *
     * @return 默认签名器实例
     */
    public static InternalAuthSigner defaultEnabled() {
        String envSecret = System.getenv("CUDX_INTERNAL_AUTH_SECRET");
        InternalAuthProperties props = new InternalAuthProperties();
        if (envSecret != null && !envSecret.isBlank()) {
            props.setSecret(envSecret.trim());
        }
        return new InternalAuthSigner(props);
    }

    /**
     * 返回当前是否启用了内部身份头签名校验。
     *
     * @return {@code true} 表示启用
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 对 Spring {@link HttpHeaders} 中已写入的身份请求头计算并附加时间戳与 HMAC 签名。
     *
     * @param headers 待签名的 HTTP 请求头
     */
    public void signHeaders(HttpHeaders headers) {
        if (!enabled || headers == null) {
            return;
        }
        if (!hasAnyIdentityHeader(headers::getFirst)) {
            return;
        }
        long nowSeconds = clock.instant().getEpochSecond();
        String sig = computeSignature(headers::getFirst, nowSeconds);
        headers.set(AuthHeaderConstants.HEADER_INTERNAL_TS, String.valueOf(nowSeconds));
        headers.set(AuthHeaderConstants.HEADER_INTERNAL_SIG, sig);
    }

    /**
     * 生成指定身份头快照对应的签名时间戳与签名值。
     *
     * @param headerLookup 请求头读取函数
     * @return 包含时间戳与签名的二元组
     */
    public SignedToken sign(Function<String, String> headerLookup) {
        long nowSeconds = clock.instant().getEpochSecond();
        String sig = computeSignature(headerLookup, nowSeconds);
        return new SignedToken(String.valueOf(nowSeconds), sig);
    }

    /**
     * 判断请求是否携带了任意受保护的身份或权限请求头。
     *
     * @param headerLookup 请求头读取函数
     * @return 若存在任一身份/权限头则返回 {@code true}
     */
    public boolean hasAnyIdentityHeader(Function<String, String> headerLookup) {
        if (headerLookup == null) {
            return false;
        }
        return hasText(headerLookup.apply(AuthHeaderConstants.HEADER_USER_ID))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_USER_NAME))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_USER_ROLES))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_USER_PERMISSIONS))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_USER_ADMIN))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_TENANT_ID))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_ORG_ID))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_ORG_CODE))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_DATA_SCOPE))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS))
                || hasText(headerLookup.apply(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF));
    }

    /**
     * 校验入站请求的内部身份签名是否合法且在允许时间窗内。
     *
     * @param headerLookup 请求头读取函数
     * @return 校验通过返回 {@code true}；缺失、超时或篡改返回 {@code false}
     */
    public boolean verify(Function<String, String> headerLookup) {
        if (!enabled) {
            return true;
        }
        if (headerLookup == null) {
            return false;
        }
        String tsRaw = headerLookup.apply(AuthHeaderConstants.HEADER_INTERNAL_TS);
        String sig = headerLookup.apply(AuthHeaderConstants.HEADER_INTERNAL_SIG);
        if (!hasText(tsRaw) || !hasText(sig)) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(tsRaw.trim());
        } catch (NumberFormatException ex) {
            return false;
        }
        long now = clock.instant().getEpochSecond();
        if (Math.abs(now - ts) > maxClockSkewSeconds) {
            return false;
        }
        String expected = computeSignature(headerLookup, ts);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                sig.trim().getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * 按固定规范字段顺序计算 HMAC-SHA256 签名。
     *
     * @param headerLookup 请求头读取函数
     * @param epochSeconds 签名时间戳（秒）
     * @return Base64URL 编码的签名字符串
     */
    private String computeSignature(Function<String, String> headerLookup, long epochSeconds) {
        String canonical = buildCanonicalString(headerLookup, epochSeconds);
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            byte[] digest = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("计算内部身份 HMAC-SHA256 签名失败", ex);
        }
    }

    /**
     * 拼接全部受保护身份头与时间戳为规范签名原文。
     *
     * @param headerLookup 请求头读取函数
     * @param epochSeconds 签名时间戳（秒）
     * @return 规范化待签名字符串
     */
    private String buildCanonicalString(Function<String, String> headerLookup, long epochSeconds) {
        StringBuilder sb = new StringBuilder(256);
        sb.append(epochSeconds).append(FIELD_SEPARATOR);
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_USER_ID));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_USER_NAME));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_TENANT_ID));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_USER_ADMIN));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_USER_ROLES));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_USER_PERMISSIONS));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_ORG_ID));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_ORG_CODE));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_DATA_SCOPE));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS));
        appendNormalized(sb, headerLookup.apply(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF));
        return sb.toString();
    }

    /**
     * 将单个字段值去空白后追加至规范化签名缓冲区并附带分隔符。
     *
     * @param sb    签名原文缓冲区
     * @param value 字段原始值
     */
    private void appendNormalized(StringBuilder sb, String value) {
        if (value != null) {
            sb.append(value.trim());
        }
        sb.append(FIELD_SEPARATOR);
    }

    /**
     * 判断字符串是否非空且包含非空白字符。
     *
     * @param value 待检查字符串
     * @return 包含有效文本返回 {@code true}
     */
    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 解析内部调用签名密钥（优先使用非默认配置项，其次回退环境变量，最终回退默认开发密钥）。
     *
     * @param properties 内部认证配置属性
     * @return 生效的 HMAC 签名密钥
     */
    private static String resolveSecret(InternalAuthProperties properties) {
        if (properties != null && properties.getSecret() != null && !properties.getSecret().isBlank()) {
            String configured = properties.getSecret().trim();
            if (!AuthHeaderConstants.DEFAULT_INTERNAL_AUTH_SECRET.equals(configured)) {
                return configured;
            }
        }
        String env = System.getenv("CUDX_INTERNAL_AUTH_SECRET");
        return (env != null && !env.isBlank()) ? env.trim() : AuthHeaderConstants.DEFAULT_INTERNAL_AUTH_SECRET;
    }

    /**
     * 签名输出二元组。
     *
     * @param timestamp Unix Epoch 秒时间戳字符串
     * @param signature Base64URL 编码的 HMAC-SHA256 签名
     */
    public record SignedToken(String timestamp, String signature) {}
}
