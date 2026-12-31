package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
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
    // 加锁必须访问数据库，锁后重读不能命中当前事务加锁前的查询缓存。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            SELECT id, tenant_id, org_id, instance_id, node_execution_id, run_id,
                   source_agent_app_id, source_agent_app_code, source_agent_node_exec_id,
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

    /**
     * 按流程实例 ID 以固定主键顺序加行级排他锁（{@code FOR UPDATE}），
     * 用于流程终止与后台认领并发互斥（固定加锁顺序：{@code wf_instance -> wf_controlled_action}）。
     *
     * @param instanceId 流程实例 ID
     * @return 已加锁的受控动作列表
     */
    // 加锁必须访问数据库，锁后重读不能命中当前事务加锁前的查询缓存。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            SELECT id, tenant_id, org_id, instance_id, node_execution_id, run_id,
                   source_agent_app_id, source_agent_app_code, source_agent_node_exec_id,
                   action_code, action_version, endpoint_code, biz_object_id, biz_object_version,
                   normalized_params::text AS normalized_params, params_hash,
                   starter_id, approver_id, approved_at, status,
                   external_receipt_id, external_message, writeback_status, reconcile_assignee,
                   attempt_count, lease_owner, lease_until, created_at, updated_at
            FROM workflow_center.wf_controlled_action
            WHERE instance_id = #{instanceId}
            ORDER BY id ASC
            FOR UPDATE
            """)
    java.util.List<WfControlledActionEntity> lockAllByInstanceIdForUpdate(@Param("instanceId") UUID instanceId);

    /**
     * 查询已完成本地回写（{@code WRITEBACK_DONE}）但关联节点执行记录仍停留在 {@code WAITING_ACTION}
     * 尚未推进下游的受控动作 ID 列表，避免已完结历史动作占用恢复巡检名额。
     *
     * @param limit 单批最大条数
     * @return 待补偿续跑的受控动作 ID 列表
     */
    @Select("""
            SELECT a.id
            FROM workflow_center.wf_controlled_action a
            INNER JOIN workflow_center.wf_node_execution ne ON ne.id = a.node_execution_id
            WHERE a.status IN ('CONFIRMED', 'RECONCILED_CONFIRMED')
              AND a.writeback_status = 'DONE'
              AND ne.status = 'WAITING_ACTION'
            ORDER BY a.updated_at ASC, a.id ASC
            LIMIT #{limit}
            """)
    java.util.List<UUID> selectPendingResumeActionIds(@Param("limit") int limit);
}
