package com.cudx.cloud.workflow.instance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 流程实例终止控制协作者。
 * <p>
 * 负责在已开启事务的上下文中按固定锁序（{@code wf_instance -> wf_controlled_action}）校验在途或已生效受控外部动作，
 * 取消尚未执行的受控动作、人工审批任务与活跃节点执行记录，并将流程实例标记为已终止（CANCELLED）。
 */
public final class WorkflowInstanceTerminationSupport {

    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfTaskMapper taskMapper;
    private final WfControlledActionMapper controlledActionMapper;

    /**
     * 构造流程实例终止控制协作者。
     *
     * @param instanceMapper         流程实例数据访问器
     * @param nodeExecutionMapper    节点执行记录数据访问器
     * @param taskMapper             人工任务数据访问器
     * @param controlledActionMapper 受控外部动作数据访问器（可选）
     */
    public WorkflowInstanceTerminationSupport(
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WfControlledActionMapper controlledActionMapper
    ) {
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.taskMapper = taskMapper;
        this.controlledActionMapper = controlledActionMapper;
    }

    /**
     * 终止运行中的流程实例，需由调用方在事务边界内调用。
     *
     * @param user       当前登录用户上下文
     * @param instanceId 待终止的流程实例 ID
     * @param reason     终止原因说明
     */
    public void terminateInstance(UserContext user, UUID instanceId, String reason) {
        instanceMapper.lockInstanceExclusive(instanceId);
        WfInstanceEntity instance = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfInstanceEntity::getId, instanceId)
        );
        if (instance == null) {
            // 流程实例不存在
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NOT_FOUND);
        }
        boolean isStarter = user.userId() != null && user.userId().equals(instance.getStarterId());
        if (!isStarter && !isAdmin(user)) {
            // 仅发起人或管理员可终止该流程实例
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_TERMINATE_FORBIDDEN);
        }
        if (!WorkflowInstanceStatus.RUNNING.name().equals(instance.getStatus())
                && !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())
                && !WorkflowInstanceStatus.WAITING_ACTION.name().equals(instance.getStatus())) {
            // 当前流程实例已结束，无需终止
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_ALREADY_ENDED);
        }

        OffsetDateTime now = OffsetDateTime.now();
        // Wave 1 G2/P0-3：固定加锁顺序 wf_instance -> wf_controlled_action（FOR UPDATE），彻底消除与后台认领的并发竞态
        if (controlledActionMapper != null) {
            List<WfControlledActionEntity> lockedActions =
                    controlledActionMapper.lockAllByInstanceIdForUpdate(instanceId);
            for (WfControlledActionEntity act : lockedActions) {
                String st = act.getStatus();
                if (ControlledActionStatus.EXECUTING.name().equals(st)
                        || ControlledActionStatus.ACCEPTED.name().equals(st)
                        || ControlledActionStatus.CONFIRMED.name().equals(st)
                        || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st)
                        || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)) {
                    // 当前流程存在执行中或已确认生效的外部受控动作，禁止直接终止，请先完成核对或人工对账
                    throw BusinessException.of(WorkflowErrorCode.INSTANCE_ACTIVE_CONTROLLED_ACTION_BLOCKS_TERMINATE);
                }
            }
            for (WfControlledActionEntity act : lockedActions) {
                String st = act.getStatus();
                if (ControlledActionStatus.PENDING_APPROVAL.name().equals(st)
                        || ControlledActionStatus.APPROVED.name().equals(st)) {
                    controlledActionMapper.update(
                            new LambdaUpdateWrapper<WfControlledActionEntity>()
                                    .eq(WfControlledActionEntity::getId, act.getId())
                                    .set(WfControlledActionEntity::getStatus, ControlledActionStatus.CANCELLED.name())
                                    .set(WfControlledActionEntity::getExternalMessage,
                                            "流程实例已终止，取消尚未执行的受控外部动作"
                                                    + (reason != null && !reason.isBlank() ? "：" + reason.trim() : ""))
                                    .set(WfControlledActionEntity::getUpdatedAt, now)
                    );
                }
            }
        }

        taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instanceId)
                        .in(WfTaskEntity::getStatus, List.of(
                                WorkflowTaskStatus.PENDING.name(),
                                WorkflowTaskStatus.WAITING_TURN.name()))
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                        .set(WfTaskEntity::getHandledAt, now)
        );
        nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.RUNNING.name(),
                                WorkflowNodeExecutionStatus.WAITING.name(),
                                WorkflowNodeExecutionStatus.WAITING_JOIN.name(),
                                WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
                        .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.CANCELLED.name())
                        .set(WfNodeExecutionEntity::getFinishedAt, now)
        );

        instance.setStatus(WorkflowInstanceStatus.CANCELLED.name());
        instance.setCurrentNodeIds("[]");
        instance.setErrorMessage(reason != null && !reason.isBlank() ? reason.trim() : "已由 " + user.username() + " 终止");
        instance.setFinishedAt(now);
        instanceMapper.update(new LambdaUpdateWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getId, instance.getId())
                .set(WfInstanceEntity::getStatus, instance.getStatus())
                .set(WfInstanceEntity::getCurrentNodeIds, instance.getCurrentNodeIds(),
                        "typeHandler=" + PgJsonbStringTypeHandler.class.getName())
                .set(WfInstanceEntity::getErrorMessage, instance.getErrorMessage())
                .set(WfInstanceEntity::getFinishedAt, now)
                .set(WfInstanceEntity::getUpdatedAt, now));
    }

    /**
     * 判断当前用户是否具备管理员身份或系统内置管理员角色。
     *
     * @param user 当前登录用户上下文
     * @return 为管理员返回 {@code true}
     */
    private boolean isAdmin(UserContext user) {
        return user != null && (user.admin()
                || (user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase)));
    }

    /**
     * 规范化租户标识，为空时回退至默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
    }
}
