package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationAuthType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部系统鉴权解析器（支持 NONE / API_KEY / BEARER / BASIC / OAUTH2_CLIENT 及 OAuth2 Token 自动缓存刷新）。
 */
@Slf4j
@Component
public class AuthResolver {

    private final SecretCryptoService cryptoService;
    private final ObjectMapper objectMapper;
    private final Map<UUID, CachedToken> tokenCache = new ConcurrentHashMap<>();

    public AuthResolver(SecretCryptoService cryptoService, ObjectMapper objectMapper) {
        this.cryptoService = cryptoService;
        this.objectMapper = objectMapper;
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
                String location = str(config.get("location"), "HEADER").toUpperCase();
                if (!apiKey.isBlank()) {
                    if ("QUERY".equals(location)) {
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

    private String getOrFetchOAuth2Token(UUID systemId, Map<String, Object> config) {
        if (systemId != null) {
            CachedToken cached = tokenCache.get(systemId);
            if (cached != null && cached.isValid()) {
                return cached.accessToken();
            }
        }
        String tokenUrl = str(config.get("tokenUrl"), "");
        String clientId = str(config.get("clientId"), "");
        String clientSecret = str(config.get("clientSecret"), "");
        String scope = str(config.get("scope"), "");
        if (tokenUrl.isBlank() || clientId.isBlank() || clientSecret.isBlank()) {
            throw new BusinessException(400, "OAuth2 鉴权配置不完整（需填写 tokenUrl、clientId、clientSecret）");
        }

        try {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofSeconds(10));
            factory.setReadTimeout(Duration.ofSeconds(15));
            RestClient client = RestClient.builder().requestFactory(factory).build();

            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", clientId);
            form.add("client_secret", clientSecret);
            if (!scope.isBlank()) {
                form.add("scope", scope);
            }

            String responseBody = client.post()
                    .uri(tokenUrl)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(String.class);

            Map<String, Object> respMap = objectMapper.readValue(
                    responseBody != null ? responseBody : "{}",
                    new TypeReference<LinkedHashMap<String, Object>>() {}
            );
            String accessToken = str(respMap.get("access_token"), "");
            if (accessToken.isBlank()) {
                throw new BusinessException(502, "OAuth2 Token 响应中缺少 access_token");
            }
            long expiresIn = 3600L;
            Object rawExp = respMap.get("expires_in");
            if (rawExp instanceof Number num) {
                expiresIn = num.longValue();
            } else if (rawExp != null) {
                try {
                    expiresIn = Long.parseLong(String.valueOf(rawExp));
                } catch (NumberFormatException ex) {
                    log.debug("Invalid OAuth2 expires_in value '{}', using default 3600s", rawExp);
                }
            }
            long safeTtl = Math.max(30L, expiresIn - 60L);
            if (systemId != null) {
                tokenCache.put(systemId, new CachedToken(accessToken, Instant.now().plusSeconds(safeTtl)));
            }
            return accessToken;
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Failed to fetch OAuth2 token from {}: {}", tokenUrl, ex.getMessage());
            throw new BusinessException(502, "获取 OAuth2 访问令牌失败：" + ex.getMessage());
        }
    }

    private String str(Object val, String defaultVal) {
        if (val == null) {
            return defaultVal;
        }
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? defaultVal : s;
    }
}
