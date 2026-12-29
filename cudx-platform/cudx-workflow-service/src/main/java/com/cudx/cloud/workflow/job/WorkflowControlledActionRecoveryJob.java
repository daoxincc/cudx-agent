package com.cudx.cloud.workflow.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.annotation.CudxJob;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import com.cudx.cloud.workflow.service.impl.WorkflowControlledActionCoordinator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 工作流受控动作全生命周期恢复与 Outbox 补偿定时任务（Wave 1 G2）。
 * <p>
 * 按固定批次依次扫描并推进：
 * <ol>
 *   <li>{@code APPROVED} 未认领动作 → 认领并执行；</li>
 *   <li>租约过期 {@code EXECUTING} 或回调丢失 {@code ACCEPTED} → 先核对外部结果，不盲目重发；</li>
 *   <li>到期 {@code PENDING} Outbox → 同事务防重回写并续跑流程；</li>
 *   <li>{@code CONFIRMED_EFFECTIVE + WRITEBACK_DONE} → 幂等补偿续跑，覆盖回写后宕机窗口。</li>
 * </ol>
 */
@Slf4j
@Component
public class WorkflowControlledActionRecoveryJob {

    private static final int BATCH_SIZE = 50;

    private final WfControlledActionMapper actionMapper;
    private final WfOutboxEventMapper outboxMapper;
    private final WorkflowControlledActionCoordinator coordinator;

    public WorkflowControlledActionRecoveryJob(
            WfControlledActionMapper actionMapper,
            WfOutboxEventMapper outboxMapper,
            WorkflowControlledActionCoordinator coordinator
    ) {
        this.actionMapper = actionMapper;
        this.outboxMapper = outboxMapper;
        this.coordinator = coordinator;
    }

    /**
     * 执行一轮受控动作恢复与 Outbox 回写巡检。
     *
     * @param context 调度上下文
     * @return 本轮处理摘要
     */
    @CudxJob("workflowControlledActionRecoveryJob")
    public JobResult runRecovery(JobContext context) {
        String workerId = "wf-worker-" + UUID.randomUUID().toString().substring(0, 8);
        return executeOneSweep(workerId);
    }

    /**
     * 以指定 workerId 执行一轮完整恢复扫描（便于多实例并发测试直接调用）。
     *
     * @param workerId 当前工作节点标识
     * @return 处理摘要结果
     */
    public JobResult executeOneSweep(String workerId) {
        OffsetDateTime now = OffsetDateTime.now();
        int claimed = 0;
        int verified = 0;
        int outboxDone = 0;
        int resumed = 0;

        // 1. 认领 APPROVED 未执行动作
        List<WfControlledActionEntity> approved = actionMapper.selectPage(
                new Page<>(1, BATCH_SIZE, false),
                new LambdaQueryWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.APPROVED.name())
                        .orderByAsc(WfControlledActionEntity::getUpdatedAt)
        ).getRecords();
        for (WfControlledActionEntity action : approved) {
            try {
                if (coordinator.claimAndExecuteApproved(action.getId(), workerId)) {
                    claimed++;
                }
            } catch (Exception ex) {
                log.warn("Failed to claim approved action {}: {}", action.getId(), ex.getMessage());
            }
        }

        // 2. 核对租约过期的 EXECUTING 与回调丢失的 ACCEPTED
        List<WfControlledActionEntity> staleOrAccepted = actionMapper.selectPage(
                new Page<>(1, BATCH_SIZE, false),
                new LambdaQueryWrapper<WfControlledActionEntity>()
                        .and(w -> w
                                .and(e -> e.eq(WfControlledActionEntity::getStatus, ControlledActionStatus.EXECUTING.name())
                                        .le(WfControlledActionEntity::getLeaseUntil, now))
                                .or()
                                .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.ACCEPTED.name()))
                        .orderByAsc(WfControlledActionEntity::getUpdatedAt)
        ).getRecords();
        for (WfControlledActionEntity action : staleOrAccepted) {
            try {
                coordinator.recoverByExternalVerification(action.getId(), workerId);
                verified++;
            } catch (Exception ex) {
                log.warn("Failed to verify stale/accepted action {}: {}", action.getId(), ex.getMessage());
            }
        }

        // 3. 补偿投递 PENDING Outbox 回写事件
        List<WfOutboxEventEntity> pendingOutbox = outboxMapper.selectPage(
                new Page<>(1, BATCH_SIZE, false),
                new LambdaQueryWrapper<WfOutboxEventEntity>()
                        .eq(WfOutboxEventEntity::getStatus, WorkflowControlledActionCoordinator.OUTBOX_PENDING)
                        .le(WfOutboxEventEntity::getNextRetryAt, now)
                        .orderByAsc(WfOutboxEventEntity::getNextRetryAt)
        ).getRecords();
        for (WfOutboxEventEntity event : pendingOutbox) {
            try {
                if (coordinator.processOutboxEvent(event.getId())) {
                    outboxDone++;
                }
            } catch (Exception ex) {
                log.warn("Outbox writeback failed for event {}: {}", event.getId(), ex.getMessage());
                coordinator.recordOutboxFailure(event.getId(), ex.getMessage());
            }
        }

        // 4. 补偿续跑已完成回写但引擎尚未推进的动作
        List<WfControlledActionEntity> doneActions = actionMapper.selectPage(
                new Page<>(1, BATCH_SIZE, false),
                new LambdaQueryWrapper<WfControlledActionEntity>()
                        .in(WfControlledActionEntity::getStatus, List.of(
                                ControlledActionStatus.CONFIRMED.name(),
                                ControlledActionStatus.RECONCILED_CONFIRMED.name()))
                        .eq(WfControlledActionEntity::getWritebackStatus, WorkflowControlledActionCoordinator.WRITEBACK_DONE)
                        .orderByDesc(WfControlledActionEntity::getUpdatedAt)
        ).getRecords();
        for (WfControlledActionEntity action : doneActions) {
            try {
                coordinator.resumeActionIfWritebackDone(action.getId());
                resumed++;
            } catch (Exception ex) {
                log.warn("Failed to compensate resume action {}: {}", action.getId(), ex.getMessage());
            }
        }

        String summary = String.format("受控动作恢复巡检完成：认领 %d，外部核对 %d，Outbox 回写 %d，续跑检查 %d",
                claimed, verified, outboxDone, resumed);
        return JobResult.success(summary);
    }
}
