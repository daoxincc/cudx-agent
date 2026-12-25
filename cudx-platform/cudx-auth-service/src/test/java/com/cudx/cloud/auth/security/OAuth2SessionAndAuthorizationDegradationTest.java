package com.cudx.cloud.auth.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;

import java.time.Duration;
import java.time.Instant;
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

        assertDoesNotThrow(() -> authService.remove(auth));
        assertNull(authService.findById("auth-fallback-1"));
        assertNull(authService.findByToken("access-token-fallback-1", OAuth2TokenType.ACCESS_TOKEN));
    }
}
