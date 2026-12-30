package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationAuthType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.ApiKeyLocation;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntSystemEntity;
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

    private final SecretCryptoService cryptoService;
    private final ObjectMapper objectMapper;
    private final IntegrationSecurityProperties securityProperties;
    private final SafeOutboundHttpClient httpClient;
    private final Map<UUID, CachedToken> tokenCache = new ConcurrentHashMap<>();
    private final Map<UUID, Object> refreshLocks = new ConcurrentHashMap<>();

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

    private record CachedToken(String accessToken, Instant expiresAt) {
        boolean isValid() {
            return accessToken != null && !accessToken.isBlank()
                    && expiresAt != null && Instant.now().isBefore(expiresAt);
        }
    }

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
                String token = getOrFetchOAuth2Token(system.getId(), config);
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
        if (systemId != null) {
            tokenCache.remove(systemId);
        }
    }

    /**
     * 获取缓存中未过期的 OAuth2 访问令牌，过期或缺失时按系统粒度加锁刷新（防并发击穿）。
     *
     * @param systemId 外部系统 ID（可为空，为空时直接拉取不缓存）
     * @param config   解密后的 OAuth2 鉴权配置
     * @return 可用的 OAuth2 Access Token
     */
    private String getOrFetchOAuth2Token(UUID systemId, Map<String, Object> config) {
        if (systemId != null) {
            // 双重检查锁：命中本地有效缓存直接返回，失效时按 systemId 串行刷新避免重复请求令牌端点
            CachedToken cached = tokenCache.get(systemId);
            if (cached != null && cached.isValid()) {
                return cached.accessToken();
            }
            Object lock = refreshLocks.computeIfAbsent(systemId, k -> new Object());
            synchronized (lock) {
                CachedToken rechecked = tokenCache.get(systemId);
                if (rechecked != null && rechecked.isValid()) {
                    return rechecked.accessToken();
                }
                return fetchOAuth2TokenSafely(systemId, config);
            }
        }
        return fetchOAuth2TokenSafely(null, config);
    }

    /**
     * 通过安全出站客户端向 OAuth2 令牌端点请求客户端凭证令牌并写入本地缓存。
     *
     * @param systemId 外部系统 ID（可为空）
     * @param config   解密后的 OAuth2 鉴权配置
     * @return 获取到的 Access Token
     */
    private String fetchOAuth2TokenSafely(UUID systemId, Map<String, Object> config) {
        String tokenUrl = str(config.get("tokenUrl"), "");
        String clientId = str(config.get("clientId"), "");
        String clientSecret = str(config.get("clientSecret"), "");
        String scope = str(config.get("scope"), "");
        if (tokenUrl.isBlank() || clientId.isBlank() || clientSecret.isBlank()) {
            // OAuth2 鉴权配置不完整（需填写 tokenUrl、clientId、clientSecret）
            throw BusinessException.of(IntegrationErrorCode.OAUTH2_CONFIG_INCOMPLETE);
        }

        try {
            StringBuilder formBody = new StringBuilder();
            appendFormField(formBody, "grant_type", "client_credentials");
            appendFormField(formBody, "client_id", clientId);
            appendFormField(formBody, "client_secret", clientSecret);
            if (!scope.isBlank()) {
                appendFormField(formBody, "scope", scope);
            }

            SafeOutboundHttpClient.OutboundRequest req = new SafeOutboundHttpClient.OutboundRequest(
                    tokenUrl,
                    "POST",
                    Map.of("Content-Type", MediaType.APPLICATION_FORM_URLENCODED_VALUE),
                    formBody.toString(),
                    15_000,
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
            long expiresIn = 3600L;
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
            // 提前 60 秒过期留出网络缓冲窗口，同时保证最小缓存 30 秒防止频繁刷新
            long safeTtl = Math.max(30L, expiresIn - 60L);
            if (systemId != null) {
                tokenCache.put(systemId, new CachedToken(accessToken, Instant.now().plusSeconds(safeTtl)));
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
