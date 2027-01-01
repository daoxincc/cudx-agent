package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.security.OAuth2SessionConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Redis 的 OAuth2 活跃会话管理服务（内置 Redis 异常有界本地降级兜底）。
 * <p>
 * 负责在令牌签发时登记 {@code jti} 活跃会话，在用户登出、刷新轮换或管理员强制踢人时立即删除会话键，
 * 配合 {@code cudx-gateway} 的实时校验实现“登出即失效 / 踢人即下线”；
 * 当 Redis 发生短暂故障或网络抖动时，记录告警日志并降级写入有界本地会话表，不阻断登录、登出或踢人主流程。
 */
@Slf4j
@Service
public class OAuth2SessionService {

    private static final int MAX_LOCAL_SESSIONS = 10_000;
    private static final Duration DEFAULT_SESSION_TTL = Duration.ofHours(2);

    private final StringRedisTemplate redisTemplate;

    /** Redis 异常时的有界本地兜底会话表（jti -> 本地会话条目）。 */
    private final Map<String, LocalSession> localSessions = new ConcurrentHashMap<>();

    private record LocalSession(String owner, Instant expiresAt) {}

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
        Instant now = Instant.now();
        Duration ttl = expiresAt == null ? DEFAULT_SESSION_TTL : Duration.between(now, expiresAt);
        // 过期或不足存储最小时间精度的会话不能重新登记。
        if (ttl.compareTo(Duration.ofMillis(1)) < 0) {
            revokeSession(jti, userId);
            return;
        }
        String sessionKey = OAuth2SessionConstants.REDIS_SESSION_PREFIX + jti;
        String owner = userId != null && !userId.isBlank() ? userId : "anonymous";
        LocalSession previousLocal = localSessions.get(jti);
        try {
            redisTemplate.opsForValue().set(sessionKey, owner, ttl);
            String userSetKey = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + owner;
            redisTemplate.opsForSet().add(userSetKey, jti);
            redisTemplate.expire(userSetKey, Duration.ofDays(7));
            // 重试成功后仅清理登记前的降级副本，保留并发写入的新会话。
            if (previousLocal != null) {
                localSessions.computeIfPresent(jti, (key, current) -> current == previousLocal ? null : current);
            }
        } catch (Exception ex) {
            log.warn("登记活跃会话至 Redis 失败，已降级写入本地会话表: jti={}, owner={}, reason={}",
                    jti, owner, ex.getMessage());
            // 存储失败耗时也属于会话有效期，降级时沿用原截止时间。
            Instant deadline = expiresAt == null ? now.plus(ttl) : expiresAt;
            if (deadline.isAfter(Instant.now())) {
                putLocalSession(jti, owner, deadline);
            }
        }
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
        localSessions.remove(jti);
        String sessionKey = OAuth2SessionConstants.REDIS_SESSION_PREFIX + jti;
        try {
            String owner = userId;
            if (owner == null || owner.isBlank()) {
                owner = redisTemplate.opsForValue().get(sessionKey);
            }
            redisTemplate.delete(sessionKey);
            if (owner != null && !owner.isBlank()) {
                redisTemplate.opsForSet().remove(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + owner, jti);
            }
        } catch (Exception ex) {
            log.warn("从 Redis 撤销单个活跃会话失败（已清理本地兜底会话）: jti={}, reason={}", jti, ex.getMessage());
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
        String normalizedUserId = userId.trim();
        // 远端登记部分成功时，同一会话可能也进入本地兜底表，按会话编号去重。
        Set<String> removed = removeLocalUserSessions(normalizedUserId);
        String userSetKey = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + normalizedUserId;
        try {
            Set<String> jtis = redisTemplate.opsForSet().members(userSetKey);
            if (jtis != null && !jtis.isEmpty()) {
                for (String jti : jtis) {
                    if (Boolean.TRUE.equals(redisTemplate.delete(OAuth2SessionConstants.REDIS_SESSION_PREFIX + jti))) {
                        removed.add(jti);
                    }
                }
                // 只移除本轮读取到的成员，保留扫描期间并发登录的新会话索引。
                redisTemplate.opsForSet().remove(userSetKey, jtis.toArray());
            }
        } catch (Exception ex) {
            log.warn("从 Redis 批量撤销用户全部活跃会话失败（已清理本地兜底会话）: userId={}, 已撤销数量={}, reason={}",
                    normalizedUserId, removed.size(), ex.getMessage());
        }
        log.info("已强制撤销用户活跃 OAuth2 会话: count={}, userId={}", removed.size(), normalizedUserId);
        return removed.size();
    }

    /**
     * 写入有界本地兜底会话表，超出上限时优先淘汰已过期条目。
     *
     * @param jti       JWT 唯一标识
     * @param owner     会话归属主体标识
     * @param expiresAt 会话过期时间戳
     */
    private void putLocalSession(String jti, String owner, Instant expiresAt) {
        if (localSessions.size() >= MAX_LOCAL_SESSIONS) {
            Instant now = Instant.now();
            localSessions.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
            if (localSessions.size() >= MAX_LOCAL_SESSIONS) {
                localSessions.clear();
            }
        }
        localSessions.put(jti, new LocalSession(owner, expiresAt));
    }

    /**
     * 清理本地兜底会话表中属于指定用户的全部会话。
     *
     * @param owner 会话归属主体标识
     * @return 实际清理的未过期本地会话编号集合
     */
    private Set<String> removeLocalUserSessions(String owner) {
        Set<String> removed = new HashSet<>();
        Instant now = Instant.now();
        for (Map.Entry<String, LocalSession> entry : localSessions.entrySet()) {
            if (owner.equals(entry.getValue().owner()) && localSessions.remove(entry.getKey(), entry.getValue())
                    && entry.getValue().expiresAt().isAfter(now)) {
                removed.add(entry.getKey());
            }
        }
        return removed;
    }
}
