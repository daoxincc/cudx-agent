package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfActionWritebackLedgerEntity;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowOutboxEventType;
import com.cudx.cloud.workflow.enums.WorkflowOutboxStatus;
import com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 受控外部动作本地回写、Outbox 消费退避与失败回写恢复协作者。
 * <p>
 * 负责同事务防重回写账本落库、Outbox 延期人工对账与失败退避、回写完成后的流程幂等续跑，
 * 以及失败回写的三阶段恢复与并行取消兄弟节点安全分类。
 */
@Slf4j
final class ControlledActionWritebackRecoverySupport {

    private final WfControlledActionMapper actionMapper;
    private final WfOutboxEventMapper outboxMapper;
    private final WfActionWritebackLedgerMapper writebackLedgerMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WorkflowEngine workflowEngine;
    private final ControlledActionWritebackHandler writebackHandler;
    private final Supplier<WfNodeExecutionMapper> nodeExecutionMapperSupplier;
    private final ControlledActionExternalResponseSupport responseSupport;
    private final ControlledActionTraceSyncSupport traceSyncSupport;
    private final TransactionTemplate requiresNewTxTemplate;
    private final int maxOutboxRetries;

    /**
     * 构造受控外部动作本地回写与恢复协作者。
     *
     * @param actionMapper                受控动作数据访问器
     * @param outboxMapper                Outbox 事件数据访问器
     * @param writebackLedgerMapper       本地回写防重账本数据访问器
     * @param instanceMapper              流程实例数据访问器
     * @param versionMapper               流程定义版本数据访问器
     * @param workflowEngine              工作流引擎
     * @param writebackHandler            本地业务回写处理器（可选）
     * @param nodeExecutionMapperSupplier 节点执行记录数据访问器提供者（实时感知 setter 注入）
     * @param responseSupport             响应解析与 JSON 安全辅助协作者
     * @param traceSyncSupport            Trace 同步与 Outbox 补偿协作者
     * @param requiresNewTxTemplate       独立新事务模板（可选）
     * @param maxOutboxRetries            Outbox 最大重试次数
     */
    ControlledActionWritebackRecoverySupport(
            WfControlledActionMapper actionMapper,
            WfOutboxEventMapper outboxMapper,
            WfActionWritebackLedgerMapper writebackLedgerMapper,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowEngine workflowEngine,
            ControlledActionWritebackHandler writebackHandler,
            Supplier<WfNodeExecutionMapper> nodeExecutionMapperSupplier,
            ControlledActionExternalResponseSupport responseSupport,
            ControlledActionTraceSyncSupport traceSyncSupport,
            TransactionTemplate requiresNewTxTemplate,
            int maxOutboxRetries
    ) {
        this.actionMapper = actionMapper;
        this.outboxMapper = outboxMapper;
        this.writebackLedgerMapper = writebackLedgerMapper;
        this.instanceMapper = instanceMapper;
        this.versionMapper = versionMapper;
        this.workflowEngine = workflowEngine;
        this.writebackHandler = writebackHandler;
        this.nodeExecutionMapperSupplier = nodeExecutionMapperSupplier;
        this.responseSupport = responseSupport;
        this.traceSyncSupport = traceSyncSupport;
        this.requiresNewTxTemplate = requiresNewTxTemplate;
        this.maxOutboxRetries = maxOutboxRetries;
    }

    /**
     * 执行单条 Outbox 本地回写并在同事务内按 {@code dedup_key} 幂等落库账本，随后触发引擎幂等续跑。
     *
     * @param outboxId Outbox 事件 ID
     * @return 是否已完成处理
     */
    boolean processOutboxEvent(UUID outboxId) {
        // P0-3：严格遵守全局锁顺序 wf_instance -> wf_outbox_event -> wf_controlled_action，消除与 terminateInstance 的并发死锁
        WfOutboxEventEntity pre = outboxMapper.selectById(outboxId);
        if (pre == null || WorkflowOutboxStatus.DONE.name().equals(pre.getStatus())
                || WorkflowOutboxStatus.FAILED.name().equals(pre.getStatus())) {
            return false;
        }
        boolean isTraceSync = WorkflowOutboxEventType.TRACE_START_SYNC.name().equals(pre.getEventType())
                || WorkflowOutboxEventType.TRACE_RECEIPT_PATCH.name().equals(pre.getEventType());
        if (!isTraceSync && pre.getInstanceId() != null) {
            instanceMapper.lockInstanceExclusive(pre.getInstanceId());
        }
        WfOutboxEventEntity event = outboxMapper.lockByIdForUpdate(outboxId);
        if (event == null || WorkflowOutboxStatus.DONE.name().equals(event.getStatus())
                || WorkflowOutboxStatus.FAILED.name().equals(event.getStatus())) {
            return false;
        }
        // P1：支持 Trace 启动登记与回执补写的持久化补偿重试，确保审计记录最终完整落库
        if (WorkflowOutboxEventType.TRACE_START_SYNC.name().equals(event.getEventType())
                || WorkflowOutboxEventType.TRACE_RECEIPT_PATCH.name().equals(event.getEventType())) {
            return traceSyncSupport.processTraceSyncOutboxEvent(event);
        }
        WfControlledActionEntity action = actionMapper.lockByIdForUpdate(event.getActionId());
        if (action == null) {
            traceSyncSupport.markOutboxFailed(event, "关联受控动作记录不存在");
            return false;
        }
        if (!responseSupport.parseStatus(action.getStatus()).isConfirmedEffective()) {
            traceSyncSupport.markOutboxFailed(event, "受控动作未处于已确认生效态，拒绝回写");
            return false;
        }

        OffsetDateTime now = OffsetDateTime.now();
        // 1. 同一事务内按 (tenant_id, dedup_key) 幂等落库本地回写防重账本
        WfActionWritebackLedgerEntity ledger = new WfActionWritebackLedgerEntity();
        ledger.setId(UuidV7Util.nextId());
        ledger.setTenantId(event.getTenantId());
        ledger.setDedupKey(event.getDedupKey());
        ledger.setActionId(action.getId());
        ledger.setInstanceId(action.getInstanceId());
        ledger.setExternalReceiptId(responseSupport.safeStr(action.getExternalReceiptId()));
        ledger.setPayloadJson(event.getPayloadJson() != null ? event.getPayloadJson() : "{}");
        ledger.setCreatedAt(now);
        int insertedLedger = writebackLedgerMapper.insertIgnoreConflict(ledger);

        // 1.1 仅在防重账本首次写入成功时执行本地业务状态回写（同一事务提交，宕机重入零重复回写）
        Map<String, Object> bizWritebackResult = Map.of();
        if (insertedLedger > 0 && writebackHandler != null) {
            Map<String, Object> wb = writebackHandler.applyBusinessWriteback(action, event);
            if (wb != null) {
                bizWritebackResult = wb;
            }
        }

        // 2. 同事务标记 Outbox 完成与动作 writeback_status = DONE
        outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                .eq(WfOutboxEventEntity::getId, event.getId())
                .set(WfOutboxEventEntity::getStatus, WorkflowOutboxStatus.DONE.name())
                .set(WfOutboxEventEntity::getLastError, null)
                .set(WfOutboxEventEntity::getUpdatedAt, now));

        actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, action.getId())
                .set(WfControlledActionEntity::getWritebackStatus, ControlledActionWritebackStatus.DONE.name())
                .set(WfControlledActionEntity::getUpdatedAt, now));

        // 3. 仅在外部确认生效且本地回写完成后，按 action 绑定节点原子续跑流程引擎
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("actionId", action.getId().toString());
        output.put("externalReceiptId", responseSupport.safeStr(action.getExternalReceiptId()));
        output.put("writebackStatus", ControlledActionWritebackStatus.DONE.name());
        if (!bizWritebackResult.isEmpty()) {
            output.put("businessWriteback", bizWritebackResult);
        }
        resumeWorkflowForAction(action, true, "外部已确认生效且本地回写成功", output);
        return true;
    }

    /**
     * 当 Outbox 续跑因监听器结果未确认（{@code IN_PROGRESS}）或历史响应载荷损坏而需要等待人工核实对账时，
     * 仅记录原因并温和推迟下次巡检时间，**不递增重试计数**，避免等待人工处理期间耗尽重试配额导致流程被误判为 FAILED。
     *
     * @param outboxId Outbox 事件 ID
     * @param reason   等待人工处理的原因说明
     */
    void deferOutboxForReconciliation(UUID outboxId, String reason) {
        WfOutboxEventEntity pre = outboxMapper.selectById(outboxId);
        if (pre == null || WorkflowOutboxStatus.DONE.name().equals(pre.getStatus())
                || WorkflowOutboxStatus.FAILED.name().equals(pre.getStatus())) {
            return;
        }
        if (pre.getInstanceId() != null) {
            instanceMapper.lockInstanceExclusive(pre.getInstanceId());
        }
        WfOutboxEventEntity event = outboxMapper.lockByIdForUpdate(outboxId);
        if (event == null || WorkflowOutboxStatus.DONE.name().equals(event.getStatus())
                || WorkflowOutboxStatus.FAILED.name().equals(event.getStatus())) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                .eq(WfOutboxEventEntity::getId, event.getId())
                .set(WfOutboxEventEntity::getStatus, WorkflowOutboxStatus.PENDING.name())
                .set(WfOutboxEventEntity::getNextRetryAt, now.plusSeconds(30L))
                .set(WfOutboxEventEntity::getLastError, responseSupport.safeStr(reason))
                .set(WfOutboxEventEntity::getUpdatedAt, now));
    }

    /**
     * 记录 Outbox 回写失败并在重试耗尽时收敛动作与流程实例为 FAILED。
     *
     * @param outboxId Outbox 事件 ID
     * @param errorMsg 失败原因
     */
    void recordOutboxFailure(UUID outboxId, String errorMsg) {
        // P0-2：严格遵守全局锁顺序 wf_instance -> wf_outbox_event -> wf_controlled_action，消除重试耗尽续跑与终止的死锁
        WfOutboxEventEntity pre = outboxMapper.selectById(outboxId);
        if (pre == null || WorkflowOutboxStatus.DONE.name().equals(pre.getStatus())
                || WorkflowOutboxStatus.FAILED.name().equals(pre.getStatus())) {
            return;
        }
        if (pre.getInstanceId() != null) {
            instanceMapper.lockInstanceExclusive(pre.getInstanceId());
        }
        WfOutboxEventEntity event = outboxMapper.lockByIdForUpdate(outboxId);
        if (event == null || WorkflowOutboxStatus.DONE.name().equals(event.getStatus())
                || WorkflowOutboxStatus.FAILED.name().equals(event.getStatus())) {
            return;
        }
        int nextRetry = (event.getRetryCount() != null ? event.getRetryCount() : 0) + 1;
        OffsetDateTime now = OffsetDateTime.now();
        if (nextRetry >= maxOutboxRetries) {
            traceSyncSupport.markOutboxFailed(event, errorMsg);
            WfControlledActionEntity action = actionMapper.lockByIdForUpdate(event.getActionId());
            if (action != null) {
                actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getId, action.getId())
                        .set(WfControlledActionEntity::getWritebackStatus, ControlledActionWritebackStatus.FAILED.name())
                        .set(WfControlledActionEntity::getUpdatedAt, now));
                resumeWorkflowForAction(action, false, "本地回写重试耗尽: " + responseSupport.safeStr(errorMsg), Map.of());
            }
            return;
        }
        outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                .eq(WfOutboxEventEntity::getId, event.getId())
                .set(WfOutboxEventEntity::getStatus, WorkflowOutboxStatus.PENDING.name())
                .set(WfOutboxEventEntity::getRetryCount, nextRetry)
                .set(WfOutboxEventEntity::getNextRetryAt, now.plusSeconds(10L * nextRetry))
                .set(WfOutboxEventEntity::getLastError, errorMsg)
                .set(WfOutboxEventEntity::getUpdatedAt, now));
    }

    /**
     * 幂等续跑已完成回写但尚未推进的受控动作（覆盖“续跑已认领、引擎未推进前宕机”恢复窗口）。
     *
     * @param actionId 受控动作 ID
     */
    void resumeActionIfWritebackDone(UUID actionId) {
        // P0-3：与 terminateInstance 统一锁顺序 wf_instance -> wf_controlled_action
        WfControlledActionEntity pre = actionMapper.selectById(actionId);
        if (pre == null) {
            return;
        }
        if (pre.getInstanceId() != null) {
            instanceMapper.lockInstanceExclusive(pre.getInstanceId());
        }
        WfControlledActionEntity action = actionMapper.lockByIdForUpdate(actionId);
        if (action == null) {
            return;
        }
        if (responseSupport.parseStatus(action.getStatus()).isConfirmedEffective()
                && ControlledActionWritebackStatus.DONE.name().equals(action.getWritebackStatus())) {
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("actionId", action.getId().toString());
            output.put("externalReceiptId", responseSupport.safeStr(action.getExternalReceiptId()));
            output.put("writebackStatus", ControlledActionWritebackStatus.DONE.name());
            resumeWorkflowForAction(action, true, "回写完成补偿续跑", output);
        }
    }

    /**
     * 针对“外部写入已确认生效，但本地回写重试耗尽（WRITEBACK_FAILED）”的受控动作，
     * 不重发外部写入请求，采用多阶段独立事务恢复并补做本地回写与并行兄弟分支续跑。
     *
     * @param actionId 受控动作 ID
     * @param operator 操作人标识
     * @return 恢复后的受控动作实体
     */
    WfControlledActionEntity retryFailedWriteback(UUID actionId, String operator) {
        if (actionId == null) {
            // 受控动作 ID 不能为空
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_ID_REQUIRED);
        }

        // 阶段 1：独立事务重置 Outbox、恢复失败节点/实例挂起态，并重新调度因本次失败被连带取消的未完成并行兄弟分支
        WritebackRetryPlan plan = runInNewTx(() -> prepareWritebackRetryInTx(actionId, operator));

        // 阶段 2：在全新独立事务中执行本次防重本地回写与续跑；若业务回写再次抛异常，独立事务完整回滚（含防重账本），
        // 绝不污染阶段 1 已提交的恢复态，交由定时巡检继续重试
        try {
            runInNewTx(() -> {
                processOutboxEvent(plan.outboxId());
                return null;
            });
        } catch (Exception ex) {
            log.warn("受控动作 {} 立即重试本地回写失败（事务已干净回滚），将由定时恢复任务继续重试，原因：{}",
                    actionId, ex.getMessage());
        }
        // 阶段 3：若存在在实例 FAILED 期间已完成本地回写（WRITEBACK_DONE）而被跳过续跑的并行兄弟动作，立即幂等补做续跑
        for (UUID doneSiblingActionId : plan.resumeDoneSiblingActionIds()) {
            try {
                runInNewTx(() -> {
                    resumeActionIfWritebackDone(doneSiblingActionId);
                    return null;
                });
            } catch (Exception ex) {
                log.warn("已完成本地回写的并行兄弟动作 {} 立即补做续跑失败，原因：{}",
                        doneSiblingActionId, ex.getMessage());
            }
        }
        return actionMapper.selectById(actionId);
    }

    /**
     * 加锁加载实例与流程图并唤醒流程引擎从受控动作节点继续执行或收敛失败。
     *
     * @param action    受控动作实体
     * @param succeeded 动作是否确认生效且完成回写
     * @param message   结果说明
     * @param output    写回节点的输出载荷
     */
    void resumeWorkflowForAction(
            WfControlledActionEntity action,
            boolean succeeded,
            String message,
            Map<String, Object> output
    ) {
        if (action.getInstanceId() == null || action.getNodeExecutionId() == null) {
            return;
        }
        instanceMapper.lockInstanceExclusive(action.getInstanceId());
        WfInstanceEntity instance = instanceMapper.selectById(action.getInstanceId());
        if (instance == null) {
            return;
        }
        WfDefinitionVersionEntity version = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion())
        );
        if (version == null) {
            return;
        }
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        workflowEngine.resumeFromControlledAction(
                instance, graph, action.getNodeExecutionId(),
                new WorkflowEngine.ControlledActionResumeResult(succeeded, message, output));
    }

    /**
     * 幂等写入受控动作确认生效后的本地回写 Outbox 事件。
     *
     * @param action    受控动作实体
     * @param receiptId 外部回执号
     * @param now       当前时间
     */
    void enqueueWritebackOutbox(WfControlledActionEntity action, String receiptId, OffsetDateTime now) {
        WfOutboxEventEntity outbox = new WfOutboxEventEntity();
        outbox.setId(UuidV7Util.nextId());
        outbox.setTenantId(action.getTenantId());
        outbox.setActionId(action.getId());
        outbox.setInstanceId(action.getInstanceId());
        outbox.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
        outbox.setDedupKey("wb:" + action.getId());
        outbox.setPayloadJson(responseSupport.writeJsonSafe(Map.of(
                "actionId", action.getId().toString(),
                "actionCode", responseSupport.safeStr(action.getActionCode()),
                "bizObjectId", responseSupport.safeStr(action.getBizObjectId()),
                "externalReceiptId", receiptId
        )));
        outbox.setStatus(WorkflowOutboxStatus.PENDING.name());
        outbox.setRetryCount(0);
        outbox.setNextRetryAt(now);
        outbox.setCreatedAt(now);
        outbox.setUpdatedAt(now);
        outboxMapper.insertIgnoreConflict(outbox);
    }

    /**
     * 失败本地回写的恢复计划。
     *
     * @param outboxId                   待重试的 Outbox 事件 ID
     * @param instanceId                 流程实例 ID
     * @param resumeDoneSiblingActionIds 已完成本地回写需补做续跑的并行兄弟动作 ID 列表
     */
    private record WritebackRetryPlan(UUID outboxId, UUID instanceId, List<UUID> resumeDoneSiblingActionIds) {}

    /**
     * 连带取消的并行兄弟节点分类恢复计划。
     *
     * @param redispatchNodeIds         可安全重新调度的节点 ID 列表
     * @param restoreWaitingActionExecs 需恢复为 WAITING_ACTION 的节点执行记录列表
     * @param resumeDoneActionIds       已完成本地回写需补做续跑的受控动作 ID 列表
     */
    private record SiblingRecoveryPlan(
            List<String> redispatchNodeIds,
            List<WfNodeExecutionEntity> restoreWaitingActionExecs,
            List<UUID> resumeDoneActionIds
    ) {}

    /**
     * 在独立事务中准备失败本地回写的恢复计划：重置动作与 Outbox 状态、恢复失败节点/实例挂起态，并分类处理连带取消的并行兄弟节点。
     *
     * @param actionId 受控动作 ID
     * @param operator 操作人标识
     * @return 本地回写恢复计划
     */
    private WritebackRetryPlan prepareWritebackRetryInTx(UUID actionId, String operator) {
        WfControlledActionEntity pre = actionMapper.selectById(actionId);
        if (pre == null) {
            // 受控动作记录不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECORD_NOT_FOUND);
        }
        // 严格遵守全局锁序 wf_instance -> wf_controlled_action
        if (pre.getInstanceId() != null) {
            instanceMapper.lockInstanceExclusive(pre.getInstanceId());
        }
        WfControlledActionEntity action = actionMapper.lockByIdForUpdate(actionId);
        if (action == null) {
            // 受控动作记录不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECORD_NOT_FOUND);
        }
        ControlledActionStatus status = responseSupport.parseStatus(action.getStatus());
        if (!status.isConfirmedEffective()
                || !ControlledActionWritebackStatus.FAILED.name().equals(action.getWritebackStatus())) {
            // 仅外部已确认生效且本地回写失败（WRITEBACK_FAILED）的受控动作支持补做本地回写
            throw BusinessException.of(
                    WorkflowErrorCode.CONTROLLED_ACTION_WRITEBACK_RETRY_NOT_ALLOWED,
                    action.getStatus(),
                    action.getWritebackStatus()
            );
        }

        OffsetDateTime now = OffsetDateTime.now();
        // 1. 重置动作回写状态为 PENDING
        actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, actionId)
                .set(WfControlledActionEntity::getWritebackStatus, ControlledActionWritebackStatus.PENDING.name())
                .set(WfControlledActionEntity::getExternalMessage,
                        "人工触发本地回写恢复（操作人：" + responseSupport.safeStr(operator) + "）")
                .set(WfControlledActionEntity::getUpdatedAt, now));

        // 2. 恢复节点执行记录与流程实例至 WAITING_ACTION，并区分处理被本次失败连带取消的并行兄弟节点：
        //    - 绑定在途/已生效受控动作的兄弟节点：严禁重派二次审批，仅将原节点恢复为 WAITING_ACTION 并纳入 currentNodeIds 等待原动作闭环；
        //    - 无在途外部动作的未完成兄弟节点：安全重新调度派单。
        List<String> redispatchSiblings = List.of();
        List<UUID> resumeDoneSiblingActionIds = List.of();
        List<String> restoredWaitingActionNodeIds = new ArrayList<>();
        WfNodeExecutionMapper nodeExecutionMapper = nodeExecutionMapperSupplier.get();
        if (nodeExecutionMapper != null && action.getNodeExecutionId() != null) {
            WfNodeExecutionEntity nodeExec = nodeExecutionMapper.selectById(action.getNodeExecutionId());
            if (nodeExec != null && WorkflowNodeExecutionStatus.FAILED.name().equals(nodeExec.getStatus())) {
                restoredWaitingActionNodeIds.add(nodeExec.getNodeId());
                if (action.getInstanceId() != null) {
                    SiblingRecoveryPlan siblingPlan = classifyCancelledParallelSiblings(
                            action.getInstanceId(), action.getId(), nodeExec.getNodeId(), nodeExec.getFinishedAt());
                    redispatchSiblings = siblingPlan.redispatchNodeIds();
                    resumeDoneSiblingActionIds = siblingPlan.resumeDoneActionIds();
                    for (WfNodeExecutionEntity inflightExec : siblingPlan.restoreWaitingActionExecs()) {
                        nodeExecutionMapper.update(new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                                .eq(WfNodeExecutionEntity::getId, inflightExec.getId())
                                .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.CANCELLED.name())
                                .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_ACTION.name())
                                .set(WfNodeExecutionEntity::getFinishedAt, null));
                        if (inflightExec.getNodeId() != null && !restoredWaitingActionNodeIds.contains(inflightExec.getNodeId())) {
                            restoredWaitingActionNodeIds.add(inflightExec.getNodeId());
                        }
                    }
                }
                nodeExecutionMapper.update(new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getId, nodeExec.getId())
                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.FAILED.name())
                        .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_ACTION.name())
                        .set(WfNodeExecutionEntity::getErrorMessage, null)
                        .set(WfNodeExecutionEntity::getFinishedAt, null));
                if (action.getInstanceId() != null) {
                    WfInstanceEntity instance = instanceMapper.selectById(action.getInstanceId());
                    if (instance != null && WorkflowInstanceStatus.FAILED.name().equals(instance.getStatus())) {
                        instance.setStatus(WorkflowInstanceStatus.WAITING_ACTION.name());
                        instance.setCurrentNodeIds(responseSupport.writeJsonSafe(restoredWaitingActionNodeIds));
                        instance.setErrorMessage(null);
                        instance.setFinishedAt(null);
                        // 显式清除失败信息，避免已恢复的挂起实例仍显示为已结束。
                        int restored = instanceMapper.update(new LambdaUpdateWrapper<WfInstanceEntity>()
                                .eq(WfInstanceEntity::getId, instance.getId())
                                .eq(WfInstanceEntity::getStatus, WorkflowInstanceStatus.FAILED.name())
                                .set(WfInstanceEntity::getStatus, instance.getStatus())
                                .set(WfInstanceEntity::getCurrentNodeIds, instance.getCurrentNodeIds(),
                                        "typeHandler=" + PgJsonbStringTypeHandler.class.getName())
                                .set(WfInstanceEntity::getErrorMessage, null)
                                .set(WfInstanceEntity::getFinishedAt, null)
                                .set(WfInstanceEntity::getUpdatedAt, now));
                        if (restored == 0) {
                            // 仅执行失败的流程实例支持重试，状态变化时回滚本次恢复。
                            throw BusinessException.of(WorkflowErrorCode.INSTANCE_RETRY_ONLY_FAILED);
                        }
                        if (!redispatchSiblings.isEmpty()) {
                            WorkflowGraph graph = loadInstanceGraph(instance);
                            if (graph != null) {
                                workflowEngine.resumeCancelledSiblingNodes(instance, graph, redispatchSiblings);
                            }
                        }
                    }
                }
            }
        }

        // 3. 重新激活失败的 Outbox 事件（若不存在则补建一条）
        List<WfOutboxEventEntity> existingOutboxes = outboxMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<WfOutboxEventEntity>()
                        .eq(WfOutboxEventEntity::getActionId, actionId)
                        .eq(WfOutboxEventEntity::getEventType, WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name())
                        .orderByDesc(WfOutboxEventEntity::getUpdatedAt)
        ).getRecords();
        WfOutboxEventEntity outbox = (existingOutboxes != null && !existingOutboxes.isEmpty())
                ? existingOutboxes.getFirst()
                : null;
        UUID outboxId;
        if (outbox != null) {
            outboxId = outbox.getId();
            outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                    .eq(WfOutboxEventEntity::getId, outboxId)
                    .set(WfOutboxEventEntity::getStatus, WorkflowOutboxStatus.PENDING.name())
                    .set(WfOutboxEventEntity::getRetryCount, 0)
                    .set(WfOutboxEventEntity::getNextRetryAt, now)
                    .set(WfOutboxEventEntity::getLastError, null)
                    .set(WfOutboxEventEntity::getUpdatedAt, now));
        } else {
            WfOutboxEventEntity newEvent = new WfOutboxEventEntity();
            outboxId = UuidV7Util.nextId();
            newEvent.setId(outboxId);
            newEvent.setTenantId(action.getTenantId());
            newEvent.setInstanceId(action.getInstanceId());
            newEvent.setActionId(action.getId());
            newEvent.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
            newEvent.setDedupKey("action-wb:" + action.getId());
            newEvent.setPayloadJson(responseSupport.writeJsonSafe(Map.of(
                    "actionId", action.getId().toString(),
                    "externalReceiptId", responseSupport.safeStr(action.getExternalReceiptId()),
                    "retriedBy", responseSupport.safeStr(operator)
            )));
            newEvent.setStatus(WorkflowOutboxStatus.PENDING.name());
            newEvent.setRetryCount(0);
            newEvent.setNextRetryAt(now);
            outboxMapper.insert(newEvent);
        }
        return new WritebackRetryPlan(outboxId, action.getInstanceId(), resumeDoneSiblingActionIds);
    }

    /**
     * 对本次失败收敛时被连带取消的并行兄弟节点进行安全分类：
     * <ul>
     *   <li>若该节点绑定的受控动作已进入外部执行期（EXECUTING/ACCEPTED/RESULT_UNKNOWN）或已确认生效（CONFIRMED/RECONCILED_CONFIRMED），
     *       严禁重新派发第二次审批；其中尚未完成本地回写的动作节点恢复为 WAITING_ACTION 等待原动作自然闭环；</li>
     *   <li>其余未完成且无在途外部副作用的节点，列入可安全重派清单。</li>
     * </ul>
     *
     * @param instanceId      流程实例 ID
     * @param currentActionId 当前触发恢复的受控动作 ID
     * @param actionNodeId    当前受控动作所属节点 ID
     * @param failedAt        当前动作节点失败收敛时间（用于过滤同批次连带取消记录）
     * @return 并行兄弟节点的分类恢复计划
     */
    private SiblingRecoveryPlan classifyCancelledParallelSiblings(
            UUID instanceId,
            UUID currentActionId,
            String actionNodeId,
            OffsetDateTime failedAt
    ) {
        WfNodeExecutionMapper nodeExecutionMapper = nodeExecutionMapperSupplier.get();
        if (nodeExecutionMapper == null || instanceId == null) {
            return new SiblingRecoveryPlan(List.of(), List.of(), List.of());
        }
        List<WfNodeExecutionEntity> execs = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        );
        if (execs == null || execs.isEmpty()) {
            return new SiblingRecoveryPlan(List.of(), List.of(), List.of());
        }

        // 按全局锁序已持有 wf_instance 锁，查询同实例其他受控动作状态，防止为在途/已生效动作重派二次审批
        List<WfControlledActionEntity> instanceActions = actionMapper.lockAllByInstanceIdForUpdate(instanceId);
        Map<UUID, WfControlledActionEntity> activeActionByNodeExecId = new LinkedHashMap<>();
        if (instanceActions != null) {
            for (WfControlledActionEntity act : instanceActions) {
                if (act == null || act.getNodeExecutionId() == null || act.getId().equals(currentActionId)) {
                    continue;
                }
                String st = act.getStatus();
                if (ControlledActionStatus.EXECUTING.name().equals(st)
                        || ControlledActionStatus.ACCEPTED.name().equals(st)
                        || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)
                        || ControlledActionStatus.CONFIRMED.name().equals(st)
                        || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st)) {
                    activeActionByNodeExecId.put(act.getNodeExecutionId(), act);
                }
            }
        }

        LinkedHashSet<String> redispatch = new LinkedHashSet<>();
        List<WfNodeExecutionEntity> restoreWaiting = new ArrayList<>();
        List<UUID> resumeDoneActionIds = new ArrayList<>();
        Set<String> seenNodeIds = new HashSet<>();
        for (WfNodeExecutionEntity exec : execs) {
            if (exec == null || exec.getNodeId() == null || exec.getNodeId().equals(actionNodeId)) {
                continue;
            }
            if (!seenNodeIds.add(exec.getNodeId())) {
                continue;
            }
            if (!WorkflowNodeExecutionStatus.CANCELLED.name().equalsIgnoreCase(exec.getStatus())) {
                continue;
            }
            if (WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(exec.getNodeType())) {
                continue;
            }
            if (failedAt != null && exec.getFinishedAt() != null
                    && Math.abs(Duration.between(failedAt, exec.getFinishedAt()).getSeconds()) > 5L) {
                continue;
            }
            WfControlledActionEntity boundActiveAction = activeActionByNodeExecId.get(exec.getId());
            if (boundActiveAction != null) {
                // 严禁重派二次审批：无论原动作仍在途还是已在实例 FAILED 期间提前完成 WRITEBACK_DONE，
                // 只要原节点仍停在 CANCELLED，一律恢复为 WAITING_ACTION 并纳入 currentNodeIds；
                // 若其已完成本地回写，还需触发幂等补偿续跑以防 JOIN(ALL) 缺分支。
                restoreWaiting.add(exec);
                if (responseSupport.parseStatus(boundActiveAction.getStatus()).isConfirmedEffective()
                        && ControlledActionWritebackStatus.DONE.name().equals(boundActiveAction.getWritebackStatus())) {
                    resumeDoneActionIds.add(boundActiveAction.getId());
                }
                continue;
            }
            redispatch.add(exec.getNodeId());
        }
        return new SiblingRecoveryPlan(List.copyOf(redispatch), restoreWaiting, List.copyOf(resumeDoneActionIds));
    }

    /**
     * 根据流程实例绑定的定义 ID 与版本号加载并解析流程图模型。
     *
     * @param instance 流程实例实体
     * @return 流程定义图模型（版本或画布缺失时返回 {@code null}）
     */
    private WorkflowGraph loadInstanceGraph(WfInstanceEntity instance) {
        if (instance == null || instance.getDefinitionId() == null || instance.getVersion() == null) {
            return null;
        }
        WfDefinitionVersionEntity version = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion())
        );
        if (version == null || version.getGraphJson() == null) {
            return null;
        }
        return workflowEngine.parseGraph(version.getGraphJson());
    }

    /**
     * 在独立新事务（REQUIRES_NEW）中执行回调逻辑；未装配事务管理器时直接执行。
     *
     * @param action 待执行的事务逻辑
     * @param <T>    返回值类型
     * @return 执行结果
     */
    private <T> T runInNewTx(Supplier<T> action) {
        if (requiresNewTxTemplate == null) {
            return action.get();
        }
        return requiresNewTxTemplate.execute(status -> action.get());
    }
}
