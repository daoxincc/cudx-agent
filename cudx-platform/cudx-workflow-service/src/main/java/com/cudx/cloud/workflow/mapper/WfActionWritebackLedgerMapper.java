package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfActionWritebackLedgerEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 受控动作本地回写防重账本 Mapper。
 */
@Mapper
public interface WfActionWritebackLedgerMapper extends BaseMapper<WfActionWritebackLedgerEntity> {

    /**
     * 按 {@code (tenant_id, dedup_key)} 幂等落库业务回写账本；即使 worker 在标记 Outbox 完成前宕机，
     * 补偿重试也不会重复写入业务状态。
     *
     * @param ledger 账本记录
     * @return 实际插入行数（1 表示首次生效，0 表示幂等重入已存在）
     */
    @Insert("""
            INSERT INTO workflow_center.wf_action_writeback_ledger (
                id, tenant_id, dedup_key, action_id, instance_id, external_receipt_id, payload_json, created_at
            ) VALUES (
                #{ledger.id}, #{ledger.tenantId}, #{ledger.dedupKey}, #{ledger.actionId},
                #{ledger.instanceId}, #{ledger.externalReceiptId},
                CAST(#{ledger.payloadJson} AS jsonb), #{ledger.createdAt}
            )
            ON CONFLICT (tenant_id, dedup_key) DO NOTHING
            """)
    int insertIgnoreConflict(@Param("ledger") WfActionWritebackLedgerEntity ledger);
}
