package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.security.OAuth2SessionConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link OAuth2SessionService} Redis 活跃会话登记与强制下线单元测试。
 */
@ExtendWith(MockitoExtension.class)
class OAuth2SessionServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @Mock
    private SetOperations<String, String> setOps;

    private OAuth2SessionService service;

    @BeforeEach
    void setUp() {
        service = new OAuth2SessionService(redisTemplate);
    }

    @Test
    void registerSession_persistsSessionAndUserIndex() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);

        service.registerSession(" ", "user-1", Instant.now().plusSeconds(300));
        verify(valueOps, never()).set(any(), any(), any(Duration.class));

        service.registerSession("jti-1", "user-1", Instant.now().plusSeconds(600));
        verify(valueOps).set(eq(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-1"), eq("user-1"), any(Duration.class));
        verify(setOps).add(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + "user-1", "jti-1");
        verify(redisTemplate).expire(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + "user-1", Duration.ofDays(7));

        service.registerSession("jti-2", null, null);
        verify(valueOps).set(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-2", "anonymous", Duration.ofSeconds(7200));
    }

    @Test
    void revokeSession_looksUpOwnerWhenMissingAndDeletesKeys() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);
        when(valueOps.get(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-1")).thenReturn("user-9");

        service.revokeSession("", "user-9");
        verify(redisTemplate, never()).delete(any(String.class));

        service.revokeSession("jti-1", null);
        verify(redisTemplate).delete(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-1");
        verify(setOps).remove(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + "user-9", "jti-1");
    }

    @Test
    void revokeAllUserSessions_deletesAllActiveSessionsAndReturnsCount() {
        assertEquals(0L, service.revokeAllUserSessions(" "));

        when(redisTemplate.opsForSet()).thenReturn(setOps);
        String userSetKey = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + "user-1";
        when(setOps.members(userSetKey)).thenReturn(Set.of("jti-a", "jti-b"));
        when(redisTemplate.delete(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-a")).thenReturn(true);
        when(redisTemplate.delete(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-b")).thenReturn(false);

        long count = service.revokeAllUserSessions(" user-1 ");

        assertEquals(1L, count);
        // 快照读出后可能并发注册新会话，不能删除整个用户索引。
        verify(redisTemplate, never()).delete(userSetKey);
        verify(setOps).remove(eq(userSetKey), any(Object[].class));
    }

    /** 登录索引更新到一半时网络异常，同一会话在本地和远端只应统计一次。 */
    @Test
    void countsPartiallyRegisteredSessionOnce() {
        String index = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + "user-1";
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);
        when(redisTemplate.expire(index, Duration.ofDays(7))).thenThrow(new IllegalStateException("超时"));
        service.registerSession("jti-a", "user-1", Instant.now().plusSeconds(300));
        when(setOps.members(index)).thenReturn(Set.of("jti-a"));
        when(redisTemplate.delete(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-a")).thenReturn(true);

        assertEquals(1L, service.revokeAllUserSessions("user-1"));
        verify(setOps).remove(index, "jti-a");
    }

    /** 已过期的访问令牌不应重新登记成活跃会话。 */
    @Test
    void expiredSessionIsRemovedInsteadOfRegistered() {
        when(redisTemplate.opsForSet()).thenReturn(setOps);
        service.registerSession("expired", "user-1", Instant.now().minusSeconds(5));
        verify(redisTemplate, never()).opsForValue();
        verify(redisTemplate).delete(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "expired");
        verify(setOps).remove(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + "user-1", "expired");
    }

    /** 短期令牌的会话有效期不能被延长到一分钟。 */
    @Test
    void shortSessionUsesRemainingLifetime() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);
        service.registerSession("short", "user-1", Instant.now().plusSeconds(15));
        verify(valueOps).set(eq(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "short"), eq("user-1"),
                argThat((Duration ttl) -> ttl.isPositive() && ttl.compareTo(Duration.ofSeconds(15)) <= 0));
    }

    /** 重试登记成功后，其他节点已撤销的会话不能在本机重复计数。 */
    @Test
    void successfulRetryDiscardsLocalSessionAfterRemoteRevocation() {
        when(redisTemplate.opsForValue()).thenThrow(new IllegalStateException("首次登记失败")).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);
        Instant deadline = Instant.now().plusSeconds(300);
        service.registerSession("retry", "user-1", deadline);
        service.registerSession("retry", "user-1", deadline);

        String index = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + "user-1";
        verify(setOps).add(index, "retry");
        when(setOps.members(index)).thenReturn(Set.of());
        assertEquals(0L, service.revokeAllUserSessions("user-1"));
    }
}
