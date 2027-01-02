package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationAuthType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.cudx.cloud.integration.enums.ApiKeyLocation;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部系统鉴权解析器（支持 NONE / API_KEY / BEARER / BASIC / OAUTH2_CLIENT 及 OAuth2 Token 安全刷新与并发防击穿）。
 */
@Slf4j
@Component
public class AuthResolver {

    private static final int MAX_TOKEN_RESPONSE_BYTES = 256 * 1024;
    private static final int TOKEN_REQUEST_TIMEOUT_MS = 15_000;
    private static final long DEFAULT_EXPIRES_IN_SECONDS = 3600L;
    private static final long TOKEN_EXPIRY_BUFFER_SECONDS = 60L;

    private final SecretCryptoService cryptoService;
    private final ObjectMapper objectMapper;
    private final IntegrationSecurityProperties securityProperties;
    private final SafeOutboundHttpClient httpClient;
    private final Map<UUID, RefreshSlot> refreshSlots = new ConcurrentHashMap<>();

    /**
     * 构造外部系统鉴权解析器。
     *
     * @param cryptoService      凭证加解密服务
     * @param objectMapper       JSON 序列化器
     * @param securityProperties 集成安全出站配置
     */
    public AuthResolver(
            SecretCryptoService cryptoService,
            ObjectMapper objectMapper,
            IntegrationSecurityProperties securityProperties) {
        this.cryptoService = cryptoService;
        this.objectMapper = objectMapper;
        this.securityProperties = securityProperties;
        this.httpClient = new SafeOutboundHttpClient();
    }

    /**
     * 解析后的出站鉴权信息（请求头 + Query 参数）。
     */
    public record ResolvedAuth(
            Map<String, String> headers,
            Map<String, String> queryParams
    ) {}

    /**
     * 本地缓存的 OAuth2 访问令牌条目（仅保存不可逆配置指纹与访问令牌，不缓存任何明文配置）。
     *
     * @param configFingerprint 不可逆 SHA-256 配置指纹
     * @param accessToken       OAuth2 访问令牌
     * @param expiresAt         本地安全过期时间
     */
    private record CachedToken(String configFingerprint, String accessToken, Instant expiresAt) {

        /**
         * 校验缓存令牌是否未过期且与当前系统配置指纹完全一致。
         *
         * @param expectedFingerprint 当前系统配置计算得到的 SHA-256 指纹
         * @return 指纹一致且未过期返回 {@code true}，否则返回 {@code false}
         */
        boolean isValidFor(String expectedFingerprint) {
            return expectedFingerprint != null
                    && expectedFingerprint.equals(configFingerprint)
                    && accessToken != null && !accessToken.isBlank()
                    && expiresAt != null && Instant.now().isBefore(expiresAt);
        }
    }

    /**
     * 每个系统的缓存同时作为刷新锁，驱逐后在途请求只能写入已移除的对象。
     */
    private static final class RefreshSlot {
        /** 当前配置对应的访问令牌。 */
        private volatile CachedToken token;
    }

    /**
     * 本次解析阶段临时持有的 OAuth2 客户端凭据（仅存在于调用栈，不进入缓存）。
     *
     * @param tokenUrl     OAuth2 令牌端点地址
     * @param clientId     OAuth2 客户端标识
     * @param clientSecret OAuth2 客户端密钥
     * @param scope        可选授权范围
     */
    private record OAuth2Credentials(
            String tokenUrl,
            String clientId,
            String clientSecret,
            String scope
    ) {}

    /**
     * OAuth2 令牌获取上下文（封装系统 ID、不可逆配置指纹与临时凭据以控制方法参数个数）。
     *
     * @param systemId          外部系统 ID（可为空，为空时直接拉取不缓存）
     * @param configFingerprint 不可逆 SHA-256 配置指纹
     * @param credentials       已校验的 OAuth2 客户端凭据
     */
    private record OAuth2CacheContext(
            UUID systemId,
            String configFingerprint,
            OAuth2Credentials credentials
    ) {}

    /**
     * 根据外部系统配置解析本次出站调用所需的鉴权头或 Query 参数。
     *
     * @param system 外部系统连接器实体
     * @return 解析后的鉴权头与 Query 参数
     */
    public ResolvedAuth resolve(IntSystemEntity system) {
        Map<String, String> headers = new LinkedHashMap<>();
        Map<String, String> queryParams = new LinkedHashMap<>();
        IntegrationAuthType authType = IntegrationAuthType.parseOrDefault(system.getAuthType());
        if (authType == IntegrationAuthType.NONE) {
            return new ResolvedAuth(headers, queryParams);
        }

        Map<String, Object> config = cryptoService.decryptConfig(system.getAuthConfigEnc());
        switch (authType) {
            case API_KEY -> {
                String keyName = str(config.get("keyName"), "X-API-Key");
                String apiKey = str(config.get("apiKey"), "");
                ApiKeyLocation location = ApiKeyLocation.parseOrDefault(str(config.get("location"), ApiKeyLocation.HEADER.name()));
                if (!apiKey.isBlank()) {
                    if (location == ApiKeyLocation.QUERY) {
                        queryParams.put(keyName, apiKey);
                    } else {
                        headers.put(keyName, apiKey);
                    }
                }
            }
            case BEARER -> {
                String token = str(config.get("token"), "");
                if (!token.isBlank()) {
                    String prefix = str(config.get("prefix"), "Bearer");
                    headers.put("Authorization", prefix.isBlank() ? token : prefix + " " + token);
                }
            }
            case BASIC -> {
                String username = str(config.get("username"), "");
                String password = str(config.get("password"), "");
                String encoded = Base64.getEncoder()
                        .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
                headers.put("Authorization", "Basic " + encoded);
            }
            case OAUTH2_CLIENT -> {
                OAuth2Credentials credentials = extractAndValidateOAuth2Credentials(config);
                // 使用结构化序列化保留字段边界，鉴权配置只使用密文参与摘要。
                String configFingerprint = ControlledActionTokenSigner.sha256Hex(objectMapper.writeValueAsString(
                        new String[]{system.getTenantId(), system.getBaseUrl(), system.getAuthConfigEnc()}));
                OAuth2CacheContext cacheContext = new OAuth2CacheContext(system.getId(), configFingerprint, credentials);
                String token = getOrFetchOAuth2Token(cacheContext);
                headers.put("Authorization", "Bearer " + token);
            }
            default -> {
                // NONE
            }
        }
        return new ResolvedAuth(headers, queryParams);
    }

    /**
     * 清除指定外部系统的 OAuth2 Token 缓存（在修改凭证或手动测试连接时调用）。
     *
     * @param systemId 外部系统 ID
     */
    public void evictToken(UUID systemId) {
        if (systemId == null) {
            return;
        }
        refreshSlots.remove(systemId);
    }

    /**
     * 提取并校验 OAuth2 客户端模式必填配置项。
     *
     * @param config 解密后的 OAuth2 鉴权配置
     * @return 校验通过的 OAuth2 凭据对象
     */
    private OAuth2Credentials extractAndValidateOAuth2Credentials(Map<String, Object> config) {
        String tokenUrl = str(config.get("tokenUrl"), "");
        String clientId = str(config.get("clientId"), "");
        String clientSecret = str(config.get("clientSecret"), "");
        String scope = str(config.get("scope"), "");
        if (tokenUrl.isBlank() || clientId.isBlank() || clientSecret.isBlank()) {
            // OAuth2 鉴权配置不完整（需填写 tokenUrl、clientId、clientSecret）
            throw BusinessException.of(IntegrationErrorCode.OAUTH2_CONFIG_INCOMPLETE);
        }
        return new OAuth2Credentials(tokenUrl, clientId, clientSecret, scope);
    }

    /**
     * 按系统串行刷新，同一系统的新配置即使未收到驱逐通知也不会使用旧令牌。
     *
     * @param ctx 本次令牌请求上下文
     * @return 可用的访问令牌
     */
    private String getOrFetchOAuth2Token(OAuth2CacheContext ctx) {
        if (ctx.systemId() == null) {
            return fetchOAuth2TokenSafely(ctx, null);
        }
        RefreshSlot slot = refreshSlots.computeIfAbsent(ctx.systemId(), key -> new RefreshSlot());
        CachedToken cached = slot.token;
        if (cached != null && cached.isValidFor(ctx.configFingerprint())) {
            return cached.accessToken();
        }
        synchronized (slot) {
            CachedToken current = slot.token;
            if (current != null && current.isValidFor(ctx.configFingerprint())) {
                return current.accessToken();
            }
            slot.token = null;
            return fetchOAuth2TokenSafely(ctx, slot);
        }
    }

    /**
     * 通过安全出站客户端换取令牌，只写入本次刷新持有的缓存对象。
     *
     * @param ctx 本次令牌请求上下文
     * @param slot 当前缓存对象，无系统标识时为空
     * @return 获取到的访问令牌
     */
    private String fetchOAuth2TokenSafely(OAuth2CacheContext ctx, RefreshSlot slot) {
        UUID systemId = ctx.systemId();
        OAuth2Credentials credentials = ctx.credentials();

        try {
            StringBuilder formBody = new StringBuilder();
            appendFormField(formBody, "grant_type", "client_credentials");
            appendFormField(formBody, "client_id", credentials.clientId());
            appendFormField(formBody, "client_secret", credentials.clientSecret());
            if (!credentials.scope().isBlank()) {
                appendFormField(formBody, "scope", credentials.scope());
            }

            SafeOutboundHttpClient.OutboundRequest req = new SafeOutboundHttpClient.OutboundRequest(
                    credentials.tokenUrl(),
                    "POST",
                    Map.of("Content-Type", MediaType.APPLICATION_FORM_URLENCODED_VALUE),
                    formBody.toString(),
                    TOKEN_REQUEST_TIMEOUT_MS,
                    securityProperties.isStrictExternalOnly(),
                    MAX_TOKEN_RESPONSE_BYTES
            );
            SafeOutboundHttpClient.OutboundResponse resp = httpClient.execute(req);
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("OAuth2 令牌端点返回非 2xx 状态码: statusCode={}, systemId={}", resp.statusCode(), systemId);
                // 获取外部系统访问令牌失败（HTTP {0}）
                throw BusinessException.of(IntegrationErrorCode.OAUTH2_TOKEN_FETCH_HTTP_FAILED, resp.statusCode());
            }

            Map<String, Object> respMap = objectMapper.readValue(
                    resp.body() != null && !resp.body().isBlank() ? resp.body() : "{}",
                    new TypeReference<LinkedHashMap<String, Object>>() {}
            );
            String accessToken = str(respMap.get("access_token"), "");
            if (accessToken.isBlank()) {
                // OAuth2 Token 响应中缺少 access_token
                throw BusinessException.of(IntegrationErrorCode.OAUTH2_ACCESS_TOKEN_MISSING);
            }
            long expiresIn = DEFAULT_EXPIRES_IN_SECONDS;
            Object rawExp = respMap.get("expires_in");
            if (rawExp instanceof Number num) {
                expiresIn = num.longValue();
            } else if (rawExp != null) {
                try {
                    expiresIn = Long.parseLong(String.valueOf(rawExp));
                } catch (NumberFormatException ex) {
                    log.debug("OAuth2 响应 expires_in 值非法（'{}'），回退默认有效期 3600 秒", rawExp);
                }
            }
            // 剩余时间不足缓冲窗口时只用于本次调用，不延长短期令牌的有效期。
            if (slot != null && expiresIn > TOKEN_EXPIRY_BUFFER_SECONDS) {
                Instant expiresAt = Instant.now().plusSeconds(expiresIn - TOKEN_EXPIRY_BUFFER_SECONDS);
                slot.token = new CachedToken(ctx.configFingerprint(), accessToken, expiresAt);
            }
            return accessToken;
        } catch (BusinessException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            // 获取外部系统访问令牌已中止
            throw BusinessException.of(IntegrationErrorCode.OAUTH2_TOKEN_FETCH_INTERRUPTED);
        } catch (Exception ex) {
            log.warn("获取 OAuth2 访问令牌失败: systemId={}, reason={}", systemId, ex.getMessage());
            // 获取外部系统访问令牌失败，请检查鉴权配置与网络连通性
            throw BusinessException.of(IntegrationErrorCode.OAUTH2_TOKEN_FETCH_FAILED);
        }
    }

    /**
     * 向 {@code application/x-www-form-urlencoded} 表单缓冲追加经过 URL 编码的键值字段。
     *
     * @param sb    表单内容缓冲区
     * @param key   表单字段名
     * @param value 表单字段值
     */
    private void appendFormField(StringBuilder sb, String key, String value) {
        if (!sb.isEmpty()) {
            sb.append('&');
        }
        sb.append(URLEncoder.encode(key, StandardCharsets.UTF_8))
                .append('=')
                .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
    }

    /**
     * 将对象安全转为去首尾空白的字符串，为空或空白时返回默认值。
     *
     * @param val        原始值
     * @param defaultVal 兜底默认值
     * @return 非空字符串结果
     */
    private String str(Object val, String defaultVal) {
        if (val == null) {
            return defaultVal;
        }
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? defaultVal : s;
    }
}
