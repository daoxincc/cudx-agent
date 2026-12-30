package com.cudx.cloud.system.service.impl;

import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.AuthScopeSnapshot;
import com.cudx.cloud.system.service.AuthScopeCacheService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 基于 Redis 的动态数据权限与 RBAC 权威快照缓存及版本失效服务实现。
 * <p>
 * 支持事务提交后触发版本号递增（{@code afterCommit}），并内置 Redis 不可用时的优雅降级。
 */
@Slf4j
@Service
public class AuthScopeCacheServiceImpl implements AuthScopeCacheService {

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectMapper objectMapper;

    /**
     * 构造方法，注入可选 Redis 模板提供者与 Jackson 序列化器。
     *
     * @param redisTemplateProvider 字符串 Redis 模板提供者
     * @param objectMapper          Jackson 3 JSON 序列化器
     */
    public AuthScopeCacheServiceImpl(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper
    ) {
        this.redisTemplateProvider = redisTemplateProvider;
        this.objectMapper = objectMapper;
    }

    /**
     * 读取指定租户与用户当前的复合权限版本号。
     *
     * @param tenantId 租户标识
     * @param userId   用户主键 ID
     * @return 复合版本号字符串（如 {@code 3:1}）
     */
    @Override
    public String currentVersion(String tenantId, UUID userId) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return AuthScopeCacheConstants.composeVersion(null, null);
        }
        String normalizedTenant = AuthScopeCacheConstants.normalizeTenant(tenantId);
        String tenantKey = AuthScopeCacheConstants.tenantVersionKey(normalizedTenant);
        String userKey = AuthScopeCacheConstants.userVersionKey(normalizedTenant,
                userId != null ? userId.toString() : null);
        try {
            List<String> values = redis.opsForValue().multiGet(List.of(tenantKey, userKey));
            String tenantVer = (values != null && !values.isEmpty()) ? values.get(0) : null;
            String userVer = (values != null && values.size() > 1) ? values.get(1) : null;
            return AuthScopeCacheConstants.composeVersion(tenantVer, userVer);
        } catch (Exception ex) {
            log.warn("从 Redis 读取权限范围版本号失败: tenantId={}, userId={}, reason={}",
                    normalizedTenant, userId, ex.getMessage());
            return AuthScopeCacheConstants.composeVersion(null, null);
        }
    }

    /**
     * 当组织 ID 集合大小超过内联阈值时，计算内容寻址引用 ID 并写入 Redis；否则返回空串。
     *
     * @param tenantId      租户标识
     * @param allowedOrgIds 允许访问的组织 ID 字符串集合
     * @return 超阈值时返回引用 ID，否则返回空串
     */
    @Override
    public String storeOrgSetIfLarge(String tenantId, Collection<String> allowedOrgIds) {
        if (allowedOrgIds == null || allowedOrgIds.size() <= AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS) {
            return "";
        }
        List<String> normalized = allowedOrgIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .toList();
        if (normalized.size() <= AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS) {
            return "";
        }
        String refId = AuthScopeCacheConstants.computeOrgSetRef(normalized);
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis != null && !refId.isBlank()) {
            String key = AuthScopeCacheConstants.orgSetKey(tenantId, refId);
            try {
                redis.opsForValue().set(key, String.join(",", normalized), AuthScopeCacheConstants.ORG_SET_TTL);
            } catch (Exception ex) {
                log.warn("写入大组织集合至 Redis 失败: key={}, reason={}", key, ex.getMessage());
            }
        }
        return refId;
    }

    /**
     * 将权威权限快照写入 Redis（超阈值组织集合同步写入内容寻址键）。
     *
     * @param tenantId    租户标识
     * @param userId      用户主键 ID
     * @param activeOrgId 当前激活组织 ID
     * @param snapshot    权限快照对象
     */
    @Override
    public void cacheSnapshot(String tenantId, UUID userId, UUID activeOrgId, AuthScopeSnapshot snapshot) {
        if (userId == null || snapshot == null) {
            return;
        }
        if (snapshot.allowedOrgIds() != null
                && snapshot.allowedOrgIds().size() > AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS) {
            storeOrgSetIfLarge(tenantId, snapshot.allowedOrgIds());
        }
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        String key = AuthScopeCacheConstants.snapshotKey(
                tenantId, userId.toString(), activeOrgId != null ? activeOrgId.toString() : null);
        try {
            String json = objectMapper.writeValueAsString(snapshot);
            redis.opsForValue().set(key, json, AuthScopeCacheConstants.SNAPSHOT_TTL);
        } catch (Exception ex) {
            log.warn("缓存权限范围快照至 Redis 失败: key={}, reason={}", key, ex.getMessage());
        }
    }

    /**
     * 按内容寻址引用 ID 从 Redis 读取大组织集合列表。
     *
     * @param tenantId 租户标识
     * @param refId    内容寻址引用 ID
     * @return 组织 ID 列表；未命中或异常返回空列表
     */
    @Override
    public List<String> getOrgSet(String tenantId, String refId) {
        if (refId == null || refId.isBlank()) {
            return List.of();
        }
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return List.of();
        }
        String key = AuthScopeCacheConstants.orgSetKey(tenantId, refId);
        try {
            String csv = redis.opsForValue().get(key);
            if (csv == null || csv.isBlank()) {
                return List.of();
            }
            return Arrays.stream(csv.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
        } catch (Exception ex) {
            log.warn("从 Redis 读取大组织集合失败: key={}, reason={}", key, ex.getMessage());
            return List.of();
        }
    }

    /**
     * 递增租户权限结构版本号（若处于活跃事务中，则在事务提交后触发，避免回滚导致误失效或读到旧数据）。
     *
     * @param tenantId 租户标识
     */
    @Override
    public void invalidateTenant(String tenantId) {
        String key = AuthScopeCacheConstants.tenantVersionKey(tenantId);
        runAfterCommitOrNow(() -> bumpVersionKey(key));
    }

    /**
     * 递增单用户权限版本号（事务提交后触发）。
     *
     * @param tenantId 租户标识
     * @param userId   用户主键 ID
     */
    @Override
    public void invalidateUser(String tenantId, UUID userId) {
        if (userId == null) {
            return;
        }
        String key = AuthScopeCacheConstants.userVersionKey(tenantId, userId.toString());
        runAfterCommitOrNow(() -> bumpVersionKey(key));
    }

    /**
     * 若当前处于活跃数据库事务中，则将任务注册到事务提交后执行；否则立即执行，避免回滚导致误递增版本号。
     *
     * @param task 待执行的缓存失效任务
     */
    private void runAfterCommitOrNow(Runnable task) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    /**
     * 原子递增 Redis 中的权限版本号键并续期 TTL。
     *
     * @param key Redis 版本号键名
     */
    private void bumpVersionKey(String key) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            redis.opsForValue().increment(key);
            redis.expire(key, AuthScopeCacheConstants.VERSION_TTL);
        } catch (Exception ex) {
            log.warn("递增 Redis 权限范围版本号键失败: key={}, reason={}", key, ex.getMessage());
        }
    }
}
