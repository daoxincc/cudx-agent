package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 工作流审批任务受控外部动作协作者：负责按固定锁序校验在途受控动作、取消未执行动作以及原子推进受控动作状态。
 */
final class WorkflowTaskControlledActionHelper {

    private final Supplier<WfControlledActionMapper> controlledActionMapperSupplier;

    /**
     * 构造方法，通过动态供应器读取最新注入的受控外部动作数据访问组件。
     *
     * @param controlledActionMapperSupplier 受控外部动作数据访问组件供应器
     */
    WorkflowTaskControlledActionHelper(Supplier<WfControlledActionMapper> controlledActionMapperSupplier) {
        this.controlledActionMapperSupplier = controlledActionMapperSupplier;
    }

    /**
     * 在已持有 {@code wf_instance} 排他锁的前提下，按固定锁序加锁检查同实例是否存在在途或已确认生效的外部受控动作
     * （供驳回退回重提使用，防止退回后重跑已生效动作）。
     *
     * @param instanceId 流程实例 ID
     * @return 存在在途或已确认生效的外部受控动作返回 {@code true}，否则返回 {@code false}
     */
    boolean hasActiveControlledActionLocked(UUID instanceId) {
        WfControlledActionMapper controlledActionMapper = controlledActionMapperSupplier.get();
        if (controlledActionMapper == null || instanceId == null) {
            return false;
        }
        List<WfControlledActionEntity> lockedActions =
                controlledActionMapper.lockAllByInstanceIdForUpdate(instanceId);
        if (lockedActions == null || lockedActions.isEmpty()) {
            return false;
        }
        for (WfControlledActionEntity act : lockedActions) {
            String st = act != null ? act.getStatus() : null;
            if (ControlledActionStatus.EXECUTING.name().equals(st)
                    || ControlledActionStatus.ACCEPTED.name().equals(st)
                    || ControlledActionStatus.CONFIRMED.name().equals(st)
                    || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st)
                    || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在已持有 {@code wf_instance} 排他锁的前提下，按固定锁序加锁检查同实例是否存在仍在途、结果未知
     * 或本地回写尚未完成的受控外部动作（供超时自动驳回使用）。
     * <p>
     * 已经 {@code CONFIRMED / RECONCILED_CONFIRMED} 且 {@code writebackStatus == DONE} 的历史动作已完成落账，
     * 不会因为后续审批节点超时终结为 {@code REJECTED} 而被重复执行或破坏一致性，因此不予阻塞。
     *
     * @param instanceId 流程实例 ID
     * @return 存在在途、结果未知或待本地回写的受控动作返回 {@code true}，否则返回 {@code false}
     */
    boolean hasInFlightOrPendingWritebackActionLocked(UUID instanceId) {
        WfControlledActionMapper controlledActionMapper = controlledActionMapperSupplier.get();
        if (controlledActionMapper == null || instanceId == null) {
            return false;
        }
        List<WfControlledActionEntity> lockedActions =
                controlledActionMapper.lockAllByInstanceIdForUpdate(instanceId);
        if (lockedActions == null || lockedActions.isEmpty()) {
            return false;
        }
        for (WfControlledActionEntity act : lockedActions) {
            if (act == null) {
                continue;
            }
            String st = act.getStatus();
            if (ControlledActionStatus.EXECUTING.name().equals(st)
                    || ControlledActionStatus.ACCEPTED.name().equals(st)
                    || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)) {
                return true;
            }
            if ((ControlledActionStatus.CONFIRMED.name().equals(st)
                    || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st))
                    && !ControlledActionWritebackStatus.DONE.name().equalsIgnoreCase(act.getWritebackStatus())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 取消同实例下尚未进入外部执行期的其他受控外部动作（含 {@code PENDING_APPROVAL} 与已 {@code APPROVED} 未认领动作）。
     *
     * @param instanceId      流程实例 ID
     * @param excludeActionId 无需取消的排除受控动作 ID（可为 null）
     * @param reason          取消原因说明
     * @param now             取消时间
     */
    void cancelOtherUnexecutedControlledActions(
            UUID instanceId,
            UUID excludeActionId,
            String reason,
            OffsetDateTime now
    ) {
        WfControlledActionMapper controlledActionMapper = controlledActionMapperSupplier.get();
        if (controlledActionMapper == null || instanceId == null) {
            return;
        }
        LambdaUpdateWrapper<WfControlledActionEntity> wrapper = new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getInstanceId, instanceId)
                .in(WfControlledActionEntity::getStatus, List.of(
                        ControlledActionStatus.PENDING_APPROVAL.name(),
                        ControlledActionStatus.APPROVED.name()))
                .set(WfControlledActionEntity::getStatus, ControlledActionStatus.CANCELLED.name())
                .set(WfControlledActionEntity::getExternalMessage, reason)
                .set(WfControlledActionEntity::getUpdatedAt, now);
        if (excludeActionId != null) {
            wrapper.ne(WfControlledActionEntity::getId, excludeActionId);
        }
        controlledActionMapper.update(wrapper);
    }

    /**
     * 若审批任务绑定了待审批受控外部动作，则将其状态原子推进为 APPROVED 并记录审批人与审批时间。
     *
     * @param task 审批任务实体
     * @param user 当前审批人上下文
     * @param now  审批通过时间
     */
    void markControlledActionApprovedIfBound(WfTaskEntity task, UserContext user, OffsetDateTime now) {
        WfControlledActionMapper controlledActionMapper = controlledActionMapperSupplier.get();
        if (controlledActionMapper == null || task.getActionId() == null) {
            return;
        }
        controlledActionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, task.getActionId())
                .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.PENDING_APPROVAL.name())
                .set(WfControlledActionEntity::getStatus, ControlledActionStatus.APPROVED.name())
                .set(WfControlledActionEntity::getApproverId, user != null ? user.userId() : null)
                .set(WfControlledActionEntity::getApprovedAt, now)
                .set(WfControlledActionEntity::getUpdatedAt, now));
    }

    /**
     * 若绑定了待审批受控外部动作，则将其状态原子更新为指定目标状态（如 REJECTED 或 EXPIRED）。
     *
     * @param actionId     受控动作 ID
     * @param targetStatus 目标状态
     * @param now          更新时间
     */
    void markControlledActionStatusIfBound(UUID actionId, ControlledActionStatus targetStatus, OffsetDateTime now) {
        WfControlledActionMapper controlledActionMapper = controlledActionMapperSupplier.get();
        if (controlledActionMapper == null || actionId == null) {
            return;
        }
        controlledActionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, actionId)
                .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.PENDING_APPROVAL.name())
                .set(WfControlledActionEntity::getStatus, targetStatus.name())
                .set(WfControlledActionEntity::getUpdatedAt, now));
    }
}
