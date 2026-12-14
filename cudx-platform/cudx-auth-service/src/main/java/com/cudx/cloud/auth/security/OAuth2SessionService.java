package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.security.OAuth2SessionConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

/**
 * 基于 Redis 的 OAuth2 活跃会话管理服务。
 * <p>
 * 负责在令牌签发时登记 {@code jti} 活跃会话，在用户登出、刷新轮换或管理员强制踢人时立即删除会话键，
 * 配合 {@code cudx-gateway} 的实时校验实现“登出即失效 / 踢人即下线”。
 */
@Slf4j
@Service
public class OAuth2SessionService {

    private final StringRedisTemplate redisTemplate;

    /**
     * 构造方法，注入字符串 Redis 模板。
     *
     * @param redisTemplate 字符串 Redis 模板
     */
    public OAuth2SessionService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 登记一条活跃访问令牌会话。
     *
     * @param jti       JWT 唯一标识
     * @param userId    用户主键 ID（客户端凭证模式为 clientId）
     * @param expiresAt 访问令牌过期时间
     */
    public void registerSession(String jti, String userId, Instant expiresAt) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        long ttlSeconds = expiresAt != null
                ? Math.max(60L, Duration.between(Instant.now(), expiresAt).getSeconds())
                : 7200L;
        String sessionKey = OAuth2SessionConstants.REDIS_SESSION_PREFIX + jti;
        String owner = userId != null && !userId.isBlank() ? userId : "anonymous";
        redisTemplate.opsForValue().set(sessionKey, owner, Duration.ofSeconds(ttlSeconds));
        String userSetKey = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + owner;
        redisTemplate.opsForSet().add(userSetKey, jti);
        redisTemplate.expire(userSetKey, Duration.ofDays(7));
    }

    /**
     * 撤销单个访问令牌会话。
     *
     * @param jti    JWT 唯一标识
     * @param userId 可选用户主键 ID（传入时同步清理用户活跃集合）
     */
    public void revokeSession(String jti, String userId) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        String sessionKey = OAuth2SessionConstants.REDIS_SESSION_PREFIX + jti;
        String owner = userId;
        if (owner == null || owner.isBlank()) {
            owner = redisTemplate.opsForValue().get(sessionKey);
        }
        redisTemplate.delete(sessionKey);
        if (owner != null && !owner.isBlank()) {
            redisTemplate.opsForSet().remove(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + owner, jti);
        }
    }

    /**
     * 强制下线指定用户的全部活跃会话。
     *
     * @param userId 用户主键 ID
     * @return 被撤销的会话数量
     */
    public long revokeAllUserSessions(String userId) {
        if (userId == null || userId.isBlank()) {
            return 0L;
        }
        String userSetKey = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + userId.trim();
        Set<String> jtis = redisTemplate.opsForSet().members(userSetKey);
        long count = 0L;
        if (jtis != null && !jtis.isEmpty()) {
            for (String jti : jtis) {
                if (Boolean.TRUE.equals(redisTemplate.delete(OAuth2SessionConstants.REDIS_SESSION_PREFIX + jti))) {
                    count++;
                }
            }
        }
        redisTemplate.delete(userSetKey);
        log.info("Revoked {} active OAuth2 sessions for userId={}", count, userId);
        return count;
    }
}
