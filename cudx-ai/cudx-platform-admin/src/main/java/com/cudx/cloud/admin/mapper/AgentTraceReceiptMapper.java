package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.AgentTraceReceiptEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * Trace 与外部动作回执事后补记关联 Mapper（Wave 1 G3）。
 * <p>
 * 使用 PostgreSQL 原生 {@code ON CONFLICT (tenant_id, trace_id) DO UPDATE} 保证乱序安全：
 * 无论 {@code registerTraceStart} 与 {@code patchTraceExternalReceipt} 谁先谁后到达，
 * 同一 {@code (tenant_id, trace_id)} 最终都会完整合并发布包版本指针与外部回执关联，绝不丢失。
 */
@Mapper
public interface AgentTraceReceiptMapper extends BaseMapper<AgentTraceReceiptEntity> {

    /**
     * 幂等登记 Trace 启动与生效发布包版本关联（若回执已先到达则原地合并，不覆盖已有 actionId/externalReceiptId）。
     *
     * @param e Trace 关联实体
     * @return 受影响行数
     */
    @Insert("""
            INSERT INTO platform_admin.agent_trace_receipt (
                id, tenant_id, trace_id, run_id, bundle_id, agent_version_id, model_snapshot_id,
                created_at, updated_at
            ) VALUES (
                #{e.id}, #{e.tenantId}, #{e.traceId}, #{e.runId},
                #{e.bundleId}, #{e.agentVersionId}, #{e.modelSnapshotId},
                #{e.createdAt}, #{e.updatedAt}
            )
            ON CONFLICT (tenant_id, trace_id) DO UPDATE SET
                run_id            = CASE WHEN EXCLUDED.run_id <> '' THEN EXCLUDED.run_id ELSE platform_admin.agent_trace_receipt.run_id END,
                bundle_id         = COALESCE(EXCLUDED.bundle_id, platform_admin.agent_trace_receipt.bundle_id),
                agent_version_id  = COALESCE(EXCLUDED.agent_version_id, platform_admin.agent_trace_receipt.agent_version_id),
                model_snapshot_id = COALESCE(EXCLUDED.model_snapshot_id, platform_admin.agent_trace_receipt.model_snapshot_id),
                updated_at        = EXCLUDED.updated_at
            """)
    int upsertTraceStart(@Param("e") AgentTraceReceiptEntity e);

    /**
     * 幂等补记外部动作回执（若回执先于 Trace 登记到达则先创建占位记录，后续启动登记到达时自动合并版本指针）。
     *
     * @param e 含 tenantId / traceId / actionId / externalReceiptId 的实体
     * @return 受影响行数
     */
    @Insert("""
            INSERT INTO platform_admin.agent_trace_receipt (
                id, tenant_id, trace_id, run_id, action_id, external_receipt_id, created_at, updated_at
            ) VALUES (
                #{e.id}, #{e.tenantId}, #{e.traceId}, '', #{e.actionId}, #{e.externalReceiptId},
                #{e.createdAt}, #{e.updatedAt}
            )
            ON CONFLICT (tenant_id, trace_id) DO UPDATE SET
                action_id           = COALESCE(EXCLUDED.action_id, platform_admin.agent_trace_receipt.action_id),
                external_receipt_id = CASE WHEN EXCLUDED.external_receipt_id IS NOT NULL AND EXCLUDED.external_receipt_id <> ''
                                           THEN EXCLUDED.external_receipt_id
                                           ELSE platform_admin.agent_trace_receipt.external_receipt_id END,
                updated_at          = EXCLUDED.updated_at
            """)
    int upsertTraceReceipt(@Param("e") AgentTraceReceiptEntity e);
}
