package com.cudx.cloud.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.audit.entity.AuditPolicyConfigEntity;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

/**
 * 审计告警与归档策略配置 Mapper。
 */
public interface AuditPolicyConfigMapper extends BaseMapper<AuditPolicyConfigEntity> {

    /**
     * 按租户原子保存完整策略，返回本次写入的数据库快照。
     * @param policy 已校验的租户策略
     * @return 包含数据库更新时间的策略
     */
    @Select(value = """
            INSERT INTO audit_center.audit_policy_config
                (id, tenant_id, session_token_spike_threshold, tool_failure_window_minutes, tool_failure_threshold,
                 guardrail_window_minutes, guardrail_threshold, login_failure_window_minutes, login_failure_threshold,
                 hot_retention_days, updated_by, updated_at)
            VALUES (#{id}, #{tenantId}, #{sessionTokenSpikeThreshold}, #{toolFailureWindowMinutes}, #{toolFailureThreshold},
                    #{guardrailWindowMinutes}, #{guardrailThreshold}, #{loginFailureWindowMinutes}, #{loginFailureThreshold},
                    #{hotRetentionDays}, #{updatedBy}, clock_timestamp())
            ON CONFLICT (tenant_id) DO UPDATE SET
                session_token_spike_threshold = EXCLUDED.session_token_spike_threshold,
                tool_failure_window_minutes = EXCLUDED.tool_failure_window_minutes,
                tool_failure_threshold = EXCLUDED.tool_failure_threshold,
                guardrail_window_minutes = EXCLUDED.guardrail_window_minutes,
                guardrail_threshold = EXCLUDED.guardrail_threshold,
                login_failure_window_minutes = EXCLUDED.login_failure_window_minutes,
                login_failure_threshold = EXCLUDED.login_failure_threshold,
                hot_retention_days = EXCLUDED.hot_retention_days, updated_by = EXCLUDED.updated_by,
                updated_at = clock_timestamp()
            RETURNING id, tenant_id, session_token_spike_threshold, tool_failure_window_minutes, tool_failure_threshold,
                      guardrail_window_minutes, guardrail_threshold, login_failure_window_minutes, login_failure_threshold,
                      hot_retention_days, updated_by, updated_at
            """, affectData = true)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    AuditPolicyConfigEntity upsert(AuditPolicyConfigEntity policy);
}
