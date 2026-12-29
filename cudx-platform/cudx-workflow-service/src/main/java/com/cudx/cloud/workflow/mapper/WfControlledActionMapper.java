package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.UUID;

/**
 * 工作流受控外部写动作 Mapper。
 */
@Mapper
public interface WfControlledActionMapper extends BaseMapper<WfControlledActionEntity> {

    /**
     * 按主键加行级排他锁（{@code FOR UPDATE}），用于单调状态机跃迁保护。
     *
     * @param actionId 受控动作 ID
     * @return 已加锁的动作实体
     */
    @Select("""
            SELECT id, tenant_id, org_id, instance_id, node_execution_id, run_id,
                   action_code, action_version, endpoint_code, biz_object_id, biz_object_version,
                   normalized_params::text AS normalized_params, params_hash,
                   starter_id, approver_id, approved_at, status,
                   external_receipt_id, external_message, writeback_status, reconcile_assignee,
                   attempt_count, lease_owner, lease_until, created_at, updated_at
            FROM workflow_center.wf_controlled_action
            WHERE id = #{actionId}
            FOR UPDATE
            """)
    WfControlledActionEntity lockByIdForUpdate(@Param("actionId") UUID actionId);
}
