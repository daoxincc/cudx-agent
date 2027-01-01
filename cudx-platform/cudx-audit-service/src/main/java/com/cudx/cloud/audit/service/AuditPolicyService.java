package com.cudx.cloud.audit.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.audit.entity.AuditPolicyConfigEntity;
import com.cudx.cloud.audit.mapper.AuditPolicyConfigMapper;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 审计实时告警规则阈值与冷热归档保留期动态策略服务。
 * <p>
 * 优先读取数据库持久化配置（带短周期本地缓存），未配置时自动回退服务端默认参数。
 */
@Slf4j
@Service
public class AuditPolicyService {

    private static final long CACHE_TTL_MS = 30_000L;

    /**
     * 审计治理策略只读视图。
     *
     * @param sessionTokenSpikeThreshold 单会话 Token 异常飙升阈值
     * @param toolFailureWindowMinutes   工具失败统计窗口（分钟）
     * @param toolFailureThreshold       工具失败告警阈值（次）
     * @param guardrailWindowMinutes     护栏拦截统计窗口（分钟）
     * @param guardrailThreshold         护栏拦截告警阈值（次）
     * @param loginFailureWindowMinutes  登录失败统计窗口（分钟）
     * @param loginFailureThreshold      登录失败告警阈值（次）
     * @param hotRetentionDays           审计热数据保留天数
     * @param updatedBy                  最近更新人
     * @param updatedAt                  最近更新时间
     */
    public record PolicySnapshot(
            long sessionTokenSpikeThreshold,
            int toolFailureWindowMinutes,
            long toolFailureThreshold,
            int guardrailWindowMinutes,
            long guardrailThreshold,
            int loginFailureWindowMinutes,
            long loginFailureThreshold,
            int hotRetentionDays,
            String updatedBy,
            OffsetDateTime updatedAt
    ) {}

    /**
     * 更新审计治理策略命令。
     *
     * @param sessionTokenSpikeThreshold 单会话 Token 异常飙升阈值
     * @param toolFailureWindowMinutes   工具失败统计窗口（分钟）
     * @param toolFailureThreshold       工具失败告警阈值（次）
     * @param guardrailWindowMinutes     护栏拦截统计窗口（分钟）
     * @param guardrailThreshold         护栏拦截告警阈值（次）
     * @param loginFailureWindowMinutes  登录失败统计窗口（分钟）
     * @param loginFailureThreshold      登录失败告警阈值（次）
     * @param hotRetentionDays           审计热数据保留天数
     */
    public record UpdatePolicyCommand(
            Long sessionTokenSpikeThreshold,
            Integer toolFailureWindowMinutes,
            Long toolFailureThreshold,
            Integer guardrailWindowMinutes,
            Long guardrailThreshold,
            Integer loginFailureWindowMinutes,
            Long loginFailureThreshold,
            Integer hotRetentionDays
    ) {}

    private record CachedPolicy(PolicySnapshot snapshot, long expiresAt) {}

    private final AuditPolicyConfigMapper policyMapper;
    private final Map<String, CachedPolicy> cache = new ConcurrentHashMap<>();

    @Value("${cudx.audit.alert.session-token-spike-threshold:50000}")
    private long defaultSessionTokenSpikeThreshold = 50000L;

    @Value("${cudx.audit.alert.tool-failure-window-minutes:10}")
    private int defaultToolFailureWindowMinutes = 10;

    @Value("${cudx.audit.alert.tool-failure-threshold:5}")
    private long defaultToolFailureThreshold = 5L;

    @Value("${cudx.audit.alert.guardrail-window-minutes:10}")
    private int defaultGuardrailWindowMinutes = 10;

    @Value("${cudx.audit.alert.guardrail-threshold:3}")
    private long defaultGuardrailThreshold = 3L;

    @Value("${cudx.audit.alert.login-failure-window-minutes:5}")
    private int defaultLoginFailureWindowMinutes = 5;

    @Value("${cudx.audit.alert.login-failure-threshold:5}")
    private long defaultLoginFailureThreshold = 5L;

    @Value("${cudx.audit.hot-retention-days:90}")
    private int defaultHotRetentionDays = 90;

    /**
     * 构造审计策略服务。
     *
     * @param policyMapper 审计策略配置 Mapper
     */
    public AuditPolicyService(AuditPolicyConfigMapper policyMapper) {
        this.policyMapper = policyMapper;
    }

    /**
     * 获取指定租户当前生效的审计告警与保留策略（带 30 秒本地缓存）。
     *
     * @param tenantId 租户标识（为空时使用默认租户）
     * @return 当前生效的策略快照
     */
    public PolicySnapshot getEffectivePolicy(String tenantId) {
        String key = normalizeTenant(tenantId);
        // 事务内读取自己的写入，不能将未提交的数据发布到进程共享缓存。
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return loadFromDbOrDefaults(key);
        }
        long now = System.currentTimeMillis();
        CachedPolicy cached = cache.get(key);
        if (cached != null && cached.expiresAt() > now) {
            return cached.snapshot();
        }
        // 同租户加载与提交后的失效互斥，避免旧查询在失效之后回填旧值。
        return cache.compute(key, (tenant, current) -> {
            if (current != null && current.expiresAt() > now) {
                return current;
            }
            return new CachedPolicy(loadFromDbOrDefaults(tenant), now + CACHE_TTL_MS);
        }).snapshot();
    }

    /**
     * 保存并刷新指定租户的审计告警与热数据保留策略。
     *
     * @param tenantId 租户标识
     * @param cmd      策略更新命令
     * @param operator 操作人用户名
     * @return 更新后的策略快照
     */
    @Transactional(rollbackFor = Exception.class)
    public PolicySnapshot savePolicy(String tenantId, UpdatePolicyCommand cmd, String operator) {
        String key = normalizeTenant(tenantId);
        String actor = (operator != null && !operator.isBlank()) ? operator.trim() : BuiltInRoleConstants.USERNAME_ADMIN;

        AuditPolicyConfigEntity existing = policyMapper.selectOne(
                new LambdaQueryWrapper<AuditPolicyConfigEntity>().eq(AuditPolicyConfigEntity::getTenantId, key)
        );
        boolean isNew = existing == null;
        AuditPolicyConfigEntity entity = isNew ? new AuditPolicyConfigEntity() : existing;
        if (isNew) {
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(key);
        }

        entity.setSessionTokenSpikeThreshold(clampLong(cmd.sessionTokenSpikeThreshold(), 1000L, 10_000_000L, defaultSessionTokenSpikeThreshold));
        entity.setToolFailureWindowMinutes(clampInt(cmd.toolFailureWindowMinutes(), 1, 1440, defaultToolFailureWindowMinutes));
        entity.setToolFailureThreshold(clampLong(cmd.toolFailureThreshold(), 1L, 1000L, defaultToolFailureThreshold));
        entity.setGuardrailWindowMinutes(clampInt(cmd.guardrailWindowMinutes(), 1, 1440, defaultGuardrailWindowMinutes));
        entity.setGuardrailThreshold(clampLong(cmd.guardrailThreshold(), 1L, 1000L, defaultGuardrailThreshold));
        entity.setLoginFailureWindowMinutes(clampInt(cmd.loginFailureWindowMinutes(), 1, 1440, defaultLoginFailureWindowMinutes));
        entity.setLoginFailureThreshold(clampLong(cmd.loginFailureThreshold(), 1L, 1000L, defaultLoginFailureThreshold));
        entity.setHotRetentionDays(clampInt(cmd.hotRetentionDays(), 7, 3650, defaultHotRetentionDays));
        if (actor != null && !actor.isBlank()) {
            entity.setUpdatedBy(actor.trim());
        }

        if (isNew) {
            policyMapper.insert(entity);
        } else {
            policyMapper.updateById(entity);
        }

        // 仅在最外层事务提交后丢弃旧值，回滚时保留原缓存。
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cache.remove(key);
            }
        });
        return toSnapshot(entity);
    }

    /**
     * 从数据库加载租户动态审计策略，查询失败或未配置时回退至服务端默认阈值。
     *
     * @param tenantId 归一化后的租户标识
     * @return 生效的策略快照
     */
    private PolicySnapshot loadFromDbOrDefaults(String tenantId) {
        try {
            AuditPolicyConfigEntity entity = policyMapper.selectOne(
                    new LambdaQueryWrapper<AuditPolicyConfigEntity>().eq(AuditPolicyConfigEntity::getTenantId, tenantId)
            );
            if (entity != null) {
                return toSnapshot(entity);
            }
        } catch (Exception ex) {
            log.warn("加载审计动态策略失败，将回退默认配置: tenantId={}, reason={}", tenantId, ex.getMessage());
        }
        return new PolicySnapshot(
                defaultSessionTokenSpikeThreshold,
                defaultToolFailureWindowMinutes,
                defaultToolFailureThreshold,
                defaultGuardrailWindowMinutes,
                defaultGuardrailThreshold,
                defaultLoginFailureWindowMinutes,
                defaultLoginFailureThreshold,
                defaultHotRetentionDays,
                "system",
                null
        );
    }

    /**
     * 将持久化策略实体转换为只读策略快照，空字段自动补齐服务端默认值。
     *
     * @param e 审计策略配置实体
     * @return 策略快照
     */
    private PolicySnapshot toSnapshot(AuditPolicyConfigEntity e) {
        return new PolicySnapshot(
                e.getSessionTokenSpikeThreshold() != null ? e.getSessionTokenSpikeThreshold() : defaultSessionTokenSpikeThreshold,
                e.getToolFailureWindowMinutes() != null ? e.getToolFailureWindowMinutes() : defaultToolFailureWindowMinutes,
                e.getToolFailureThreshold() != null ? e.getToolFailureThreshold() : defaultToolFailureThreshold,
                e.getGuardrailWindowMinutes() != null ? e.getGuardrailWindowMinutes() : defaultGuardrailWindowMinutes,
                e.getGuardrailThreshold() != null ? e.getGuardrailThreshold() : defaultGuardrailThreshold,
                e.getLoginFailureWindowMinutes() != null ? e.getLoginFailureWindowMinutes() : defaultLoginFailureWindowMinutes,
                e.getLoginFailureThreshold() != null ? e.getLoginFailureThreshold() : defaultLoginFailureThreshold,
                e.getHotRetentionDays() != null ? e.getHotRetentionDays() : defaultHotRetentionDays,
                e.getUpdatedBy(),
                e.getUpdatedAt()
        );
    }

    /**
     * 归一化租户标识，为空或空白时回退为默认租户。
     *
     * @param tenantId 原始租户标识
     * @return 归一化后的租户标识
     */
    private static String normalizeTenant(String tenantId) {
        return (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 将整型配置值收敛在合法上下界范围内，空值回退为默认值。
     *
     * @param val      待收敛的整型值
     * @param min      允许最小值
     * @param max      允许最大值
     * @param fallback 为空时的默认值
     * @return 收敛后的整型值
     */
    private static int clampInt(Integer val, int min, int max, int fallback) {
        if (val == null) {
            return fallback;
        }
        return Math.min(Math.max(val, min), max);
    }

    /**
     * 将长整型配置值收敛在合法上下界范围内，空值回退为默认值。
     *
     * @param val      待收敛的长整型值
     * @param min      允许最小值
     * @param max      允许最大值
     * @param fallback 为空时的默认值
     * @return 收敛后的长整型值
     */
    private static long clampLong(Long val, long min, long max, long fallback) {
        if (val == null) {
            return fallback;
        }
        return Math.min(Math.max(val, min), max);
    }
}
