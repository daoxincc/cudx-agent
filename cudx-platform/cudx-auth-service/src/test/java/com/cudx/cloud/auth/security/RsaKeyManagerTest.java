package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.security.OAuth2SessionConstants;
import com.nimbusds.jose.jwk.RSAKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * {@link RsaKeyManager} Redis 持久化加载、并发竞争与内存降级单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RsaKeyManagerTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @Test
    void constructor_generatesAndPersistsWhenRedisEmpty_andReusesWhenCached() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(OAuth2SessionConstants.REDIS_RSA_JWK_KEY)).thenReturn(null);
        when(valueOps.setIfAbsent(eq(OAuth2SessionConstants.REDIS_RSA_JWK_KEY), anyString())).thenReturn(true);

        RsaKeyManager first = new RsaKeyManager(redisTemplate);
        RSAKey generated = first.getRsaKey();
        assertNotNull(generated);
        assertTrue(generated.getKeyID().startsWith("cudx-rsa-"));

        // 模拟二次启动命中 Redis 缓存
        org.mockito.Mockito.verify(valueOps).setIfAbsent(OAuth2SessionConstants.REDIS_RSA_JWK_KEY, generated.toJSONString());
        when(valueOps.get(OAuth2SessionConstants.REDIS_RSA_JWK_KEY)).thenReturn(generated.toJSONString());
        RsaKeyManager second = new RsaKeyManager(redisTemplate);
        assertEquals(generated.toPublicJWK(), second.getRsaKey().toPublicJWK());
        assertTrue(second.getRsaKey().isPrivate());

        // 另一个节点抢先写入时，必须采用已持久化的同一把密钥。
        when(valueOps.get(OAuth2SessionConstants.REDIS_RSA_JWK_KEY)).thenReturn(null, generated.toJSONString());
        when(valueOps.setIfAbsent(eq(OAuth2SessionConstants.REDIS_RSA_JWK_KEY), anyString())).thenReturn(false);
        var winner = new RsaKeyManager(redisTemplate).getRsaKey();
        assertEquals(generated.toPublicJWK(), winner.toPublicJWK());
        assertTrue(winner.isPrivate());
    }

    @Test
    void constructor_handlesConcurrentWriteAndRedisFailureFallback() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(OAuth2SessionConstants.REDIS_RSA_JWK_KEY)).thenReturn(null, (String) null);
        when(valueOps.setIfAbsent(eq(OAuth2SessionConstants.REDIS_RSA_JWK_KEY), anyString())).thenReturn(false);

        RsaKeyManager concurrent = new RsaKeyManager(redisTemplate);
        assertNotNull(concurrent.getRsaKey());

        // Redis 不可用时安全降级为内存密钥对
        when(redisTemplate.opsForValue()).thenThrow(new RuntimeException("redis down"));
        RsaKeyManager fallback = new RsaKeyManager(redisTemplate);
        assertNotNull(fallback.getRsaKey());
    }
}
