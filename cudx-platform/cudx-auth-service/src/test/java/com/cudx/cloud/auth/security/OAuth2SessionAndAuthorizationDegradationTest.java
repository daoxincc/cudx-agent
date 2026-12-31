package com.cudx.cloud.auth.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link OAuth2SessionService} 与 {@link RedisOAuth2AuthorizationService} Redis 故障本地降级单元测试。
 */
class OAuth2SessionAndAuthorizationDegradationTest {

    @Test
    @DisplayName("Redis 不可用时 OAuth2SessionService 平滑降级至本地会话表，支持登记与踢人撤销")
    @SuppressWarnings("unchecked")
    void sessionService_degradesGracefullyWhenRedisDown() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenThrow(new RuntimeException("redis down"));
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));
        when(redisTemplate.delete(anyString())).thenThrow(new RuntimeException("redis down"));
        org.mockito.Mockito.doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));

        OAuth2SessionService sessionService = new OAuth2SessionService(redisTemplate);
        assertDoesNotThrow(() -> sessionService.registerSession("jti-1", "user-1", Instant.now().plusSeconds(300)));
        assertDoesNotThrow(() -> sessionService.registerSession("jti-2", "user-1", Instant.now().plusSeconds(300)));
        assertDoesNotThrow(() -> sessionService.revokeSession("jti-1", "user-1"));
        assertEquals(1L, sessionService.revokeAllUserSessions("user-1"));
        assertEquals(0L, sessionService.revokeAllUserSessions("user-1"));
    }

    @Test
    @DisplayName("Redis 不可用时 RedisOAuth2AuthorizationService 降级至本地存储，完整支持保存、按 ID/Token 查询与移除")
    @SuppressWarnings("unchecked")
    void authorizationService_degradesGracefullyWhenRedisDown() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));
        when(redisTemplate.delete(anyString())).thenThrow(new RuntimeException("redis down"));
        org.mockito.Mockito.doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));

        OAuth2SessionService sessionService = new OAuth2SessionService(redisTemplate);
        RedisOAuth2AuthorizationService authService = new RedisOAuth2AuthorizationService(redisTemplate, sessionService, 3600L);

        Instant now = Instant.now();
        OAuth2AccessToken token = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                "access-token-fallback-1",
                now,
                now.plusSeconds(600),
                Set.of("openid")
        );
        OAuth2Authorization auth = OAuth2Authorization.withRegisteredClient(
                        org.springframework.security.oauth2.server.authorization.client.RegisteredClient.withId("rc-1")
                                .clientId("cudx-web")
                                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                                .redirectUri("http://localhost:5173/callback")
                                .scope("openid")
                                .build())
                .id("auth-fallback-1")
                .principalName("alice")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .token(token, meta -> meta.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME,
                        Map.of("jti", "jti-fallback-1", "sub", "u-1")))
                .build();

        assertDoesNotThrow(() -> authService.save(auth));

        OAuth2Authorization byId = authService.findById("auth-fallback-1");
        assertNotNull(byId);
        assertEquals("alice", byId.getPrincipalName());

        OAuth2Authorization byToken = authService.findByToken("access-token-fallback-1", OAuth2TokenType.ACCESS_TOKEN);
        assertNotNull(byToken);
        assertEquals("auth-fallback-1", byToken.getId());

        OAuth2Authorization renewed = OAuth2Authorization.from(auth)
                .accessToken(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
                        "access-token-fallback-2", now, now.plusSeconds(600)))
                .build();
        authService.save(renewed);
        assertNull(authService.findByToken("access-token-fallback-1", OAuth2TokenType.ACCESS_TOKEN));
        assertNotNull(authService.findByToken("access-token-fallback-2", OAuth2TokenType.ACCESS_TOKEN));
        assertDoesNotThrow(() -> authService.remove(renewed));
        assertNull(authService.findById("auth-fallback-1"));
        assertNull(authService.findByToken("access-token-fallback-1", OAuth2TokenType.ACCESS_TOKEN));
    }

    @Test
    @DisplayName("Redis 正常路径下完整覆盖 state、code、access、refresh、id_token 的保存、反查与移除")
    @SuppressWarnings("unchecked")
    void authorizationService_coversNormalRedisSaveFindAndRemove() {
        Map<String, String> store = new HashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        org.mockito.Mockito.doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.get(anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        when(redisTemplate.delete(anyString())).thenAnswer(inv -> store.remove(inv.getArgument(0)) != null);

        OAuth2SessionService sessionService = mock(OAuth2SessionService.class);
        RedisOAuth2AuthorizationService authService = new RedisOAuth2AuthorizationService(redisTemplate, sessionService, 3600L);

        Instant now = Instant.now();
        OAuth2Authorization auth = OAuth2Authorization.withRegisteredClient(
                        org.springframework.security.oauth2.server.authorization.client.RegisteredClient.withId("rc-2")
                                .clientId("cudx-web")
                                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                                .redirectUri("http://localhost:5173/callback")
                                .scope("openid")
                                .build())
                .id("auth-normal-1")
                .principalName("bob")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .attribute(OAuth2ParameterNames.STATE, "state-val-1")
                .token(new OAuth2AuthorizationCode("code-val-1", now, now.plusSeconds(300)))
                .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-val-1", now, now.plusSeconds(600), Set.of("openid")),
                        meta -> meta.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, Map.of("jti", "jti-n1", "sub", "u-2")))
                .token(new OAuth2RefreshToken("refresh-val-1", now, now.plusSeconds(86400)))
                .token(new OidcIdToken("id-token-val-1", now, now.plusSeconds(600), Map.of("sub", "u-2")))
                .build();

        authService.save(auth);
        assertNotNull(authService.findById("auth-normal-1"));
        assertNotNull(authService.findByToken("state-val-1", new OAuth2TokenType(OAuth2ParameterNames.STATE)));
        assertNotNull(authService.findByToken("code-val-1", new OAuth2TokenType(OAuth2ParameterNames.CODE)));
        assertNotNull(authService.findByToken("access-val-1", OAuth2TokenType.ACCESS_TOKEN));
        assertNotNull(authService.findByToken("refresh-val-1", OAuth2TokenType.REFRESH_TOKEN));
        assertNotNull(authService.findByToken("id-token-val-1", new OAuth2TokenType("id_token")));
        assertNotNull(authService.findByToken("refresh-val-1", null));

        // 同一授权更新令牌后，旧索引不能再指向新令牌对应的授权。
        OAuth2Authorization renewed = OAuth2Authorization.from(auth)
                .refreshToken(new OAuth2RefreshToken("refresh-val-2", now, now.plusSeconds(86400)))
                .build();
        authService.save(renewed);
        assertNotNull(authService.findByToken("refresh-val-2", OAuth2TokenType.REFRESH_TOKEN));
        assertNull(authService.findByToken("refresh-val-1", OAuth2TokenType.REFRESH_TOKEN));
        assertNull(authService.findByToken("refresh-val-1", null));
        assertNull(authService.findByToken("id-token-val-1", new OAuth2TokenType("unsupported")));
        authService.remove(renewed);
        assertNull(authService.findById("auth-normal-1"));
        assertNull(authService.findByToken("access-val-1", OAuth2TokenType.ACCESS_TOKEN));
    }

    /** 共享存储恢复并保存新版本后，再次故障不得回退到旧授权。 */
    @Test
    @SuppressWarnings("unchecked")
    void successfulSaveRetiresPreviousLocalAuthorization() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(values);
        org.mockito.Mockito.doThrow(new IllegalStateException("首次写入失败")).doNothing()
                .when(values).set(anyString(), anyString(), any(Duration.class));
        when(values.get(anyString())).thenThrow(new IllegalStateException("读取失败"));
        var service = new RedisOAuth2AuthorizationService(redisTemplate, mock(OAuth2SessionService.class), 3600L);
        var client = org.springframework.security.oauth2.server.authorization.client.RegisteredClient.withId("rc-local")
                .clientId("web").authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN).build();
        Instant now = Instant.now();
        var original = OAuth2Authorization.withRegisteredClient(client)
                .principalName("alice").authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .refreshToken(new OAuth2RefreshToken("original", now, now.plusSeconds(600))).build();
        service.save(original);
        assertNotNull(service.findByToken("original", OAuth2TokenType.REFRESH_TOKEN));

        service.save(OAuth2Authorization.from(original)
                .refreshToken(new OAuth2RefreshToken("updated", now, now.plusSeconds(600))).build());
        assertNull(service.findById(original.getId()));
        assertNull(service.findByToken("original", OAuth2TokenType.REFRESH_TOKEN));
    }
}
