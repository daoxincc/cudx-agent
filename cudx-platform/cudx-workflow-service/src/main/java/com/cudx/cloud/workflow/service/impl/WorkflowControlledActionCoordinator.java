package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceReceiptPatchRequest;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceStartRequest;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowOutboxEventType;
import com.cudx.cloud.workflow.enums.WorkflowOutboxStatus;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.dto.ReconcileActionRequest;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfActionWritebackLedgerEntity;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 受控外部动作全生命周期状态机协调器与 Outbox 补偿处理器（Wave 1 G2）。
 * <p>
 * 覆盖四类核心可靠性保证：
 * <ol>
 *   <li><b>租约认领与防重执行</b>：认领 {@code APPROVED} 动作进入 {@code EXECUTING}，外部超时/断连后严禁盲目重发写请求；</li>
 *   <li><b>外部结果核对与保守转人工</b>：租约过期或 {@code ACCEPTED} 回调丢失时先查外部结果，普通 404/超时不判拒绝，超限转 {@code RESULT_UNKNOWN} 移交对账人；</li>
 *   <li><b>单调终态保护</b>：一旦进入 {@code CONFIRMED_EFFECTIVE} 或 {@code CONFIRMED_REJECTED}，晚到回调、旧执行者恢复或重复裁决均无法覆写；</li>
 *   <li><b>同事务防重回写 + 幂等续跑</b>：通过 {@code wf_action_writeback_ledger} 唯一去重键与 Outbox 同事务提交，并按 {@code action_id} 幂等唤醒引擎。</li>
 * </ol>
 */
@Slf4j
@Service
public class WorkflowControlledActionCoordinator {

    /** 认领执行默认租约时长（秒） */
    public static final long DEFAULT_LEASE_SECONDS = 30L;
    /** 外部结果核对连续 UNKNOWN 转人工对账阈值 */
    public static final int MAX_VERIFY_UNKNOWN_ATTEMPTS = 3;
    /** Outbox 回写最大重试次数，耗尽后收敛流程为 FAILED */
    public static final int MAX_OUTBOX_RETRIES = 5;

    private final WfControlledActionMapper actionMapper;
    private final WfOutboxEventMapper outboxMapper;
    private final WfActionWritebackLedgerMapper writebackLedgerMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WorkflowEngine workflowEngine;
    private final ControlledActionExecutionGuard executionGuard;
    private final ExternalResultQueryPort resultQueryPort;
    private final ControlledActionWritebackHandler writebackHandler;
    private final TransactionTemplate requiresNewTxTemplate;
    private final WorkflowReleaseBundleClient releaseBundleClient;
    private final ObjectMapper objectMapper;
    private WfNodeExecutionMapper nodeExecutionMapper;

    /** 可选注入节点执行记录 Mapper，用于在认领前校验绑定节点是否已被驳回或取消。 */
    @Autowired(required = false)
    public void setNodeExecutionMapper(WfNodeExecutionMapper nodeExecutionMapper) {
        this.nodeExecutionMapper = nodeExecutionMapper;
    }

    public WorkflowControlledActionCoordinator(
            WfControlledActionMapper actionMapper,
            WfOutboxEventMapper outboxMapper,
            WfActionWritebackLedgerMapper writebackLedgerMapper,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowEngine workflowEngine,
            ControlledActionExecutionGuard executionGuard,
            ExternalResultQueryPort resultQueryPort,
            ObjectMapper objectMapper
    ) {
        this(actionMapper, outboxMapper, writebackLedgerMapper, instanceMapper, versionMapper,
                workflowEngine, executionGuard, resultQueryPort, null, null, null, objectMapper);
    }

    public WorkflowControlledActionCoordinator(
            WfControlledActionMapper actionMapper,
            WfOutboxEventMapper outboxMapper,
            WfActionWritebackLedgerMapper writebackLedgerMapper,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowEngine workflowEngine,
            ControlledActionExecutionGuard executionGuard,
            ExternalResultQueryPort resultQueryPort,
            ControlledActionWritebackHandler writebackHandler,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper
    ) {
        this(actionMapper, outboxMapper, writebackLedgerMapper, instanceMapper, versionMapper,
                workflowEngine, executionGuard, resultQueryPort, writebackHandler, transactionManager, null, objectMapper);
    }

    @Autowired
    public WorkflowControlledActionCoordinator(
            WfControlledActionMapper actionMapper,
            WfOutboxEventMapper outboxMapper,
            WfActionWritebackLedgerMapper writebackLedgerMapper,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowEngine workflowEngine,
            ControlledActionExecutionGuard executionGuard,
            @Autowired(required = false) ExternalResultQueryPort resultQueryPort,
            @Autowired(required = false) ControlledActionWritebackHandler writebackHandler,
            @Autowired(required = false) PlatformTransactionManager transactionManager,
            @Autowired(required = false) WorkflowReleaseBundleClient releaseBundleClient,
            ObjectMapper objectMapper
    ) {
        this.actionMapper = actionMapper;
        this.outboxMapper = outboxMapper;
        this.writebackLedgerMapper = writebackLedgerMapper;
        this.instanceMapper = instanceMapper;
        this.versionMapper = versionMapper;
        this.workflowEngine = workflowEngine;
        this.executionGuard = executionGuard;
        this.resultQueryPort = resultQueryPort != null ? resultQueryPort : ExternalResultQueryPort.DEFAULT_UNKNOWN;
        this.writebackHandler = writebackHandler;
        if (transactionManager != null) {
            TransactionTemplate tpl = new TransactionTemplate(transactionManager);
            tpl.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.requiresNewTxTemplate = tpl;
        } else {
            this.requiresNewTxTemplate = null;
        }
        this.releaseBundleClient = releaseBundleClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 认领并执行一条已审批通过（APPROVED）的受控动作（三阶段拆离事务）。
     * <ol>
     *   <li><b>独立事务 1</b>：行锁 {@code APPROVED} 并提交 {@code EXECUTING} + 租约落盘，确保崩溃后绝不回滚重发；</li>
     *   <li><b>事务外调用</b>：执行前复核并向外部集成中心发送真实写请求；</li>
     *   <li><b>独立事务 2</b>：按外部回执或明确拒绝结果提交最终状态与 Outbox 事件。</li>
     * </ol>
     *
     * @param actionId 受控动作 ID
     * @param workerId 当前执行实例标识
     * @return 是否成功认领并推进
     */
    public boolean claimAndExecuteApproved(UUID actionId, String workerId) {
        // 阶段 1：固定加锁顺序 wf_instance -> wf_controlled_action，与 terminateInstance 严格互斥，独立事务立即提交 EXECUTING
        WfControlledActionEntity claimed = runInNewTx(() -> {
            WfControlledActionEntity pre = actionMapper.selectById(actionId);
            if (pre == null) {
                return null;
            }
            if (pre.getInstanceId() != null) {
                instanceMapper.lockInstanceExclusive(pre.getInstanceId());
                WfInstanceEntity inst = instanceMapper.selectById(pre.getInstanceId());
                if (inst != null && isInstanceClosedForExecution(inst.getStatus())) {
                    return null;
                }
            }
            WfControlledActionEntity action = actionMapper.lockByIdForUpdate(actionId);
            if (action == null || !ControlledActionStatus.APPROVED.name().equals(action.getStatus())) {
                return null;
            }
            OffsetDateTime now = OffsetDateTime.now();
            // 校验受控动作绑定的节点执行记录是否仍处于 WAITING_ACTION，防止并行驳回/失败后认领已取消分支的旧动作
            if (nodeExecutionMapper != null && action.getNodeExecutionId() != null) {
                WfNodeExecutionEntity nodeExec = nodeExecutionMapper.selectById(action.getNodeExecutionId());
                if (nodeExec == null || !WorkflowNodeExecutionStatus.WAITING_ACTION.name().equals(nodeExec.getStatus())) {
                    actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getId, actionId)
                            .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.APPROVED.name())
                            .set(WfControlledActionEntity::getStatus, ControlledActionStatus.CANCELLED.name())
                            .set(WfControlledActionEntity::getExternalMessage,
                                    "关联节点执行记录已取消或失效，自动取消尚未执行的受控外部动作")
                            .set(WfControlledActionEntity::getUpdatedAt, now));
                    return null;
                }
            }
            int nextAttempt = (action.getAttemptCount() != null ? action.getAttemptCount() : 0) + 1;
            actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                    .eq(WfControlledActionEntity::getId, actionId)
                    .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.APPROVED.name())
                    .set(WfControlledActionEntity::getStatus, ControlledActionStatus.EXECUTING.name())
                    .set(WfControlledActionEntity::getLeaseOwner, workerId)
                    .set(WfControlledActionEntity::getLeaseUntil, now.plusSeconds(DEFAULT_LEASE_SECONDS))
                    .set(WfControlledActionEntity::getAttemptCount, nextAttempt)
                    .set(WfControlledActionEntity::getUpdatedAt, now));
            action.setStatus(ControlledActionStatus.EXECUTING.name());
            action.setLeaseOwner(workerId);
            action.setLeaseUntil(now.plusSeconds(DEFAULT_LEASE_SECONDS));
            action.setAttemptCount(nextAttempt);
            return action;
        });
        if (claimed == null) {
            return false;
        }

        // 阶段 2：在数据库事务外发起外部写入调用
        Map<String, Object> params = parseJsonMap(claimed.getNormalizedParams());
        IntegrationInvokeResponse resp;
        try {
            resp = executionGuard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                    actionId, claimed.getStarterId(), params, claimed.getBizObjectVersion()));
        } catch (BusinessException ex) {
            if (ex.getCode() == 403 || ex.getCode() == 409) {
                // 本地复核未通过，已由 executionGuard 置为 PRECHECK_FAILED，在独立事务内收敛流程失败
                runInNewTx(() -> {
                    resumeWorkflowForAction(claimed, false, ex.getMessage(), Map.of());
                    return null;
                });
                return true;
            }
            // 网络超时/502 等未知异常：EXECUTING 已提交落盘，等待租约过期后先核对外部结果，绝不盲目重发！
            log.warn("受控动作 {} 外部调用结果不确定（{}），保持 EXECUTING 状态等待外部核对",
                    actionId, ex.getMessage());
            return true;
        } catch (Exception ex) {
            log.warn("受控动作 {} 外部调用发生未预期异常（{}），保持 EXECUTING 状态等待外部核对",
                    actionId, ex.getMessage());
            return true;
        }

        // 阶段 3：严格遵守全局锁顺序 wf_instance -> wf_controlled_action，在独立事务内推进状态机（避免拒绝续跑与终止死锁）
        runInNewTx(() -> {
            if (claimed.getInstanceId() != null) {
                instanceMapper.lockInstanceExclusive(claimed.getInstanceId());
            }
            WfControlledActionEntity locked = actionMapper.lockByIdForUpdate(actionId);
            if (locked == null || parseStatus(locked.getStatus()).isTerminal()) {
                return null;
            }
            if (resp.success() && resp.statusCode() >= 200 && resp.statusCode() < 300) {
                Map<String, Object> extracted = resp.extractedData() != null ? resp.extractedData() : Map.of();
                String receiptId = extractReceiptId(extracted, resp.rawBody());
                String bizStatus = extractBusinessStatus(extracted, resp.rawBody());
                if (isTerminalRejectedStatus(bizStatus)) {
                    confirmRejectedAndFailFlow(locked, ControlledActionStatus.REJECTED,
                            "外部系统返回明确业务拒绝状态[" + bizStatus + "]");
                    return null;
                }
                if (resp.statusCode() == 202 || !isTerminalEffectiveStatus(bizStatus) || receiptId.isBlank()) {
                    // 普通 2xx 未携带明确业务终态（或返回 ACCEPTED/PENDING/PROCESSING）时，严禁误判生效，一律转 ACCEPTED 等待外部查证或回调
                    actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getId, actionId)
                            .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.EXECUTING.name())
                            .set(WfControlledActionEntity::getStatus, ControlledActionStatus.ACCEPTED.name())
                            .set(WfControlledActionEntity::getExternalMessage,
                                    bizStatus.isBlank()
                                            ? "外部系统返回 HTTP " + resp.statusCode() + " 但未声明业务终态，转 ACCEPTED 等待核对"
                                            : "外部系统已受理（状态=" + bizStatus + "），等待最终结果确认")
                            .set(WfControlledActionEntity::getUpdatedAt, OffsetDateTime.now()));
                    return null;
                }
                confirmEffectiveAndEnqueueOutbox(locked, ControlledActionStatus.CONFIRMED, receiptId, "外部系统同步确认生效");
                return null;
            }

            if (resp.statusCode() == 409 || resp.statusCode() == 422 || resp.statusCode() == 400) {
                // 明确业务拒绝或远端 expectedVersion CAS 冲突
                confirmRejectedAndFailFlow(locked, ControlledActionStatus.REJECTED,
                        resp.errorMessage() != null && !resp.errorMessage().isBlank()
                                ? resp.errorMessage()
                                : "外部系统明确拒绝（HTTP " + resp.statusCode() + "）");
                return null;
            }
            // 5xx / 0（超时断连）：严禁判失败或重发，保留已提交的 EXECUTING 待租约过期后核对外部真实结果
            return null;
        });
        return true;
    }

    /**
     * 恢复租约过期的 {@code EXECUTING} 或回调丢失的 {@code ACCEPTED} 动作：
     * 事务外先查外部真实结果，再加行锁单调落库，普通 404/超时计入 UNKNOWN 超限转 {@code RESULT_UNKNOWN} 移交人工对账。
     *
     * @param actionId 受控动作 ID
     * @param workerId 当前恢复实例标识
     * @return 恢复后的最新状态
     */
    public ControlledActionStatus recoverByExternalVerification(UUID actionId, String workerId) {
        WfControlledActionEntity snapshot = actionMapper.selectById(actionId);
        if (snapshot == null) {
            // 受控动作不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_NOT_FOUND);
        }
        ControlledActionStatus preStatus = parseStatus(snapshot.getStatus());
        if (preStatus.isTerminal() || preStatus == ControlledActionStatus.RESULT_UNKNOWN) {
            return preStatus;
        }
        if (preStatus == ControlledActionStatus.EXECUTING
                && snapshot.getLeaseUntil() != null
                && snapshot.getLeaseUntil().isAfter(OffsetDateTime.now())) {
            return preStatus;
        }

        // 在事务外查询外部真实结果，避免持行锁阻塞数据库长连接
        ExternalResultQueryPort.QueryResult queryResult = resultQueryPort.queryResult(snapshot);
        if (queryResult == null) {
            queryResult = ExternalResultQueryPort.QueryResult.unknown("外部结果核对返回空响应");
        }
        ExternalResultQueryPort.QueryResult finalQueryResult = queryResult;
        return runInNewTx(() -> {
            // P0-2：先锁实例再锁动作，与 terminateInstance 严格同序，消除外部核对确认拒绝续跑时的并发死锁
            if (snapshot.getInstanceId() != null) {
                instanceMapper.lockInstanceExclusive(snapshot.getInstanceId());
            }
            WfControlledActionEntity action = actionMapper.lockByIdForUpdate(actionId);
            if (action == null) {
                // 受控动作不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_NOT_FOUND);
            }
            ControlledActionStatus current = parseStatus(action.getStatus());
            if (current.isTerminal() || current == ControlledActionStatus.RESULT_UNKNOWN) {
                return current;
            }
            if (current == ControlledActionStatus.EXECUTING
                    && action.getLeaseUntil() != null
                    && action.getLeaseUntil().isAfter(OffsetDateTime.now())) {
                return current;
            }
            return applyExternalOutcomeLocked(action, finalQueryResult, workerId);
        });
    }

    /**
     * 处理外部系统异步回调（带行锁单调终态保护，晚到旧回调无法覆盖已确认终态）。
     *
     * @param actionId       受控动作 ID
     * @param callbackResult 回调结果
     * @return 处理后的最新状态
     */
    @Transactional(rollbackFor = Exception.class)
    public ControlledActionStatus handleExternalCallback(
            UUID actionId,
            ExternalResultQueryPort.QueryResult callbackResult
    ) {
        // P0-2：先锁实例再锁动作，消除回调拒绝续跑与流程终止的并发死锁
        WfControlledActionEntity pre = actionMapper.selectById(actionId);
        if (pre == null) {
            // 受控动作不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_NOT_FOUND);
        }
        if (pre.getInstanceId() != null) {
            instanceMapper.lockInstanceExclusive(pre.getInstanceId());
        }
        WfControlledActionEntity action = actionMapper.lockByIdForUpdate(actionId);
        if (action == null) {
            // 受控动作不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_NOT_FOUND);
        }
        ControlledActionStatus current = parseStatus(action.getStatus());
        if (current.isTerminal()) {
            log.info("忽略已处于终态的受控动作 {} 晚到回调（status={}）", actionId, current);
            return current;
        }
        return applyExternalOutcomeLocked(action, callbackResult, "callback");
    }

    /**
     * 人工对账裁决接口（P1 收紧：仅允许对已进入外部执行链路且未终结的动作裁决，并校验指定对账人身份）。
     *
     * @param actionId 受控动作 ID
     * @param req      裁决请求
     * @param operator 对账人标识
     * @return 裁决后的动作实体
     */
    @Transactional(rollbackFor = Exception.class)
    public WfControlledActionEntity reconcileAction(UUID actionId, ReconcileActionRequest req, String operator) {
        // P0-2：先锁实例再锁动作，消除人工裁决拒绝续跑与流程终止的并发死锁
        WfControlledActionEntity pre = actionMapper.selectById(actionId);
        if (pre == null) {
            // 受控动作不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_NOT_FOUND);
        }
        if (pre.getInstanceId() != null) {
            instanceMapper.lockInstanceExclusive(pre.getInstanceId());
        }
        WfControlledActionEntity action = actionMapper.lockByIdForUpdate(actionId);
        if (action == null) {
            // 受控动作不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_NOT_FOUND);
        }
        ControlledActionStatus current = parseStatus(action.getStatus());
        if (current.isTerminal()) {
            // 受控动作已处于终态（{0}），禁止重复对账覆写
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_TERMINAL_RECONCILE_FORBIDDEN, current.name());
        }
        if (current != ControlledActionStatus.RESULT_UNKNOWN
                && current != ControlledActionStatus.ACCEPTED
                && current != ControlledActionStatus.EXECUTING) {
            // 仅允许对已进入外部执行链路（RESULT_UNKNOWN/ACCEPTED/EXECUTING）的动作进行人工对账，当前状态={0}
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECONCILE_STATUS_NOT_ALLOWED, current.name());
        }
        String assigned = action.getReconcileAssignee() != null ? action.getReconcileAssignee().trim() : "";
        if (!assigned.isEmpty()) {
            UserContext currentUser = UserContextHolder.get();
            boolean isAdmin = currentUser != null && currentUser.admin();
            boolean matchesOperator = operator != null && assigned.equals(operator.trim());
            boolean matchesUserId = currentUser != null && currentUser.userId() != null
                    && assigned.equals(currentUser.userId().trim());
            if (!isAdmin && !matchesOperator && !matchesUserId) {
                // 仅指定对账人（{0}）或管理员有权裁决该受控动作
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECONCILE_ASSIGNEE_FORBIDDEN, assigned);
            }
        }
        String decision = req.decision().trim().toUpperCase(Locale.ROOT);
        if ("CONFIRMED_EFFECTIVE".equals(decision)
                || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(decision)
                || ControlledActionStatus.CONFIRMED.name().equals(decision)) {
            if (req.externalReceiptId() == null || req.externalReceiptId().isBlank()) {
                // 裁决为外部已生效时必须提供外部回执号
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECONCILE_RECEIPT_REQUIRED);
            }
            confirmEffectiveAndEnqueueOutbox(action, ControlledActionStatus.RECONCILED_CONFIRMED,
                    req.externalReceiptId().trim(),
                    "人工对账裁决生效（operator=" + operator + "）：" + safeStr(req.comment()));
        } else if ("CONFIRMED_REJECTED".equals(decision)
                || ControlledActionStatus.RECONCILED_FAILED.name().equals(decision)
                || ControlledActionStatus.REJECTED.name().equals(decision)) {
            confirmRejectedAndFailFlow(action, ControlledActionStatus.RECONCILED_FAILED,
                    "人工对账裁决未生效（operator=" + operator + "）：" + safeStr(req.comment()));
        } else {
            // 不支持的对账裁决结论：{0}
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECONCILE_DECISION_UNSUPPORTED, decision);
        }
        return actionMapper.selectById(actionId);
    }

    /**
     * 执行单条 Outbox 本地回写并在同事务内按 {@code dedup_key} 幂等落库账本，随后触发引擎幂等续跑。
     *
     * @param outboxId Outbox 事件 ID
     * @return 是否已完成处理
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean processOutboxEvent(UUID outboxId) {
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
            return processTraceSyncOutboxEvent(event);
        }
        WfControlledActionEntity action = actionMapper.lockByIdForUpdate(event.getActionId());
        if (action == null) {
            markOutboxFailed(event, "关联受控动作记录不存在");
            return false;
        }
        if (!parseStatus(action.getStatus()).isConfirmedEffective()) {
            markOutboxFailed(event, "受控动作未处于已确认生效态，拒绝回写");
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
        ledger.setExternalReceiptId(safeStr(action.getExternalReceiptId()));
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
        output.put("externalReceiptId", safeStr(action.getExternalReceiptId()));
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
    @Transactional(rollbackFor = Exception.class)
    public void deferOutboxForReconciliation(UUID outboxId, String reason) {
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
                .set(WfOutboxEventEntity::getLastError, safeStr(reason))
                .set(WfOutboxEventEntity::getUpdatedAt, now));
    }

    /**
     * 记录 Outbox 回写失败并在重试耗尽时收敛动作与流程实例为 FAILED。
     *
     * @param outboxId Outbox 事件 ID
     * @param errorMsg 失败原因
     */
    @Transactional(rollbackFor = Exception.class)
    public void recordOutboxFailure(UUID outboxId, String errorMsg) {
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
        if (nextRetry >= MAX_OUTBOX_RETRIES) {
            markOutboxFailed(event, errorMsg);
            WfControlledActionEntity action = actionMapper.lockByIdForUpdate(event.getActionId());
            if (action != null) {
                actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getId, action.getId())
                        .set(WfControlledActionEntity::getWritebackStatus, ControlledActionWritebackStatus.FAILED.name())
                        .set(WfControlledActionEntity::getUpdatedAt, now));
                resumeWorkflowForAction(action, false, "本地回写重试耗尽: " + safeStr(errorMsg), Map.of());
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
    @Transactional(rollbackFor = Exception.class)
    public void resumeActionIfWritebackDone(UUID actionId) {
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
        if (parseStatus(action.getStatus()).isConfirmedEffective()
                && ControlledActionWritebackStatus.DONE.name().equals(action.getWritebackStatus())) {
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("actionId", action.getId().toString());
            output.put("externalReceiptId", safeStr(action.getExternalReceiptId()));
            output.put("writebackStatus", ControlledActionWritebackStatus.DONE.name());
            resumeWorkflowForAction(action, true, "回写完成补偿续跑", output);
        }
    }

    /**
     * 针对“外部写入已确认生效，但本地回写重试耗尽（WRITEBACK_FAILED）”的受控动作，
     * 不重发外部写入请求，采用两阶段独立事务：
     * <ol>
     *   <li><b>独立事务 1</b>：重置动作回写状态与 Outbox 为 PENDING，恢复节点/实例挂起态，并识别先前失败时被连带取消的未完成并行兄弟分支；</li>
     *   <li><b>独立事务 2</b>：在新事务中执行防重本地回写与流程续跑（若本地回写再次异常，该事务完整回滚，绝不提前提交防重账本），
     *       回写成功后若存在未完成并行兄弟分支，则重新调度兄弟分支以保证 JOIN(ALL) 正常收齐。</li>
     * </ol>
     *
     * @param actionId 受控动作 ID
     * @param operator 操作人标识
     * @return 恢复后的受控动作实体
     */
    public WfControlledActionEntity retryFailedWriteback(UUID actionId, String operator) {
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

    private record WritebackRetryPlan(UUID outboxId, UUID instanceId, List<UUID> resumeDoneSiblingActionIds) {}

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
        ControlledActionStatus status = parseStatus(action.getStatus());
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
                        "人工触发本地回写恢复（操作人：" + safeStr(operator) + "）")
                .set(WfControlledActionEntity::getUpdatedAt, now));

        // 2. 恢复节点执行记录与流程实例至 WAITING_ACTION，并区分处理被本次失败连带取消的并行兄弟节点：
        //    - 绑定在途/已生效受控动作的兄弟节点：严禁重派二次审批，仅将原节点恢复为 WAITING_ACTION 并纳入 currentNodeIds 等待原动作闭环；
        //    - 无在途外部动作的未完成兄弟节点：安全重新调度派单。
        List<String> redispatchSiblings = List.of();
        List<UUID> resumeDoneSiblingActionIds = List.of();
        List<String> restoredWaitingActionNodeIds = new java.util.ArrayList<>();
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
                        instance.setCurrentNodeIds(writeJsonSafe(restoredWaitingActionNodeIds));
                        instance.setErrorMessage(null);
                        instance.setFinishedAt(null);
                        instanceMapper.updateById(instance);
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
            newEvent.setPayloadJson(writeJsonSafe(Map.of(
                    "actionId", action.getId().toString(),
                    "externalReceiptId", safeStr(action.getExternalReceiptId()),
                    "retriedBy", safeStr(operator)
            )));
            newEvent.setStatus(WorkflowOutboxStatus.PENDING.name());
            newEvent.setRetryCount(0);
            newEvent.setNextRetryAt(now);
            outboxMapper.insert(newEvent);
        }
        return new WritebackRetryPlan(outboxId, action.getInstanceId(), resumeDoneSiblingActionIds);
    }

    private record SiblingRecoveryPlan(
            List<String> redispatchNodeIds,
            List<WfNodeExecutionEntity> restoreWaitingActionExecs,
            List<UUID> resumeDoneActionIds
    ) {}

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

        java.util.LinkedHashSet<String> redispatch = new java.util.LinkedHashSet<>();
        List<WfNodeExecutionEntity> restoreWaiting = new java.util.ArrayList<>();
        List<UUID> resumeDoneActionIds = new java.util.ArrayList<>();
        java.util.Set<String> seenNodeIds = new java.util.HashSet<>();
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
                    && Math.abs(java.time.Duration.between(failedAt, exec.getFinishedAt()).getSeconds()) > 5L) {
                continue;
            }
            WfControlledActionEntity boundActiveAction = activeActionByNodeExecId.get(exec.getId());
            if (boundActiveAction != null) {
                // 严禁重派二次审批：无论原动作仍在途还是已在实例 FAILED 期间提前完成 WRITEBACK_DONE，
                // 只要原节点仍停在 CANCELLED，一律恢复为 WAITING_ACTION 并纳入 currentNodeIds；
                // 若其已完成本地回写，还需触发幂等补偿续跑以防 JOIN(ALL) 缺分支。
                restoreWaiting.add(exec);
                if (parseStatus(boundActiveAction.getStatus()).isConfirmedEffective()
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
     * 在已持有实例锁与动作行锁的前提下，根据外部查证或回调结论单调推进受控动作状态机。
     *
     * @param action   已加锁的受控动作实体
     * @param result   外部核对或回调结论
     * @param workerId 当前执行者或回调标识
     * @return 推进后的最新动作状态
     */
    private ControlledActionStatus applyExternalOutcomeLocked(
            WfControlledActionEntity action,
            ExternalResultQueryPort.QueryResult result,
            String workerId
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        switch (result.outcome()) {
            case CONFIRMED_EFFECTIVE -> {
                String receiptId = result.externalReceiptId() != null && !result.externalReceiptId().isBlank()
                        ? result.externalReceiptId().trim()
                        : "EXT-" + action.getId();
                confirmEffectiveAndEnqueueOutbox(action, ControlledActionStatus.CONFIRMED, receiptId,
                        result.message() != null ? result.message() : "外部核对确认生效");
                return ControlledActionStatus.CONFIRMED;
            }
            case CONFIRMED_REJECTED -> {
                confirmRejectedAndFailFlow(action, ControlledActionStatus.REJECTED,
                        result.message() != null ? result.message() : "外部核对明确确认未生效");
                return ControlledActionStatus.REJECTED;
            }
            case ACCEPTED_PENDING -> {
                // 外部系统明确受理但尚未落终态，刷新租约等待后续回调或查证
                actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getId, action.getId())
                        .set(WfControlledActionEntity::getStatus, ControlledActionStatus.ACCEPTED.name())
                        .set(WfControlledActionEntity::getLeaseOwner, workerId)
                        .set(WfControlledActionEntity::getLeaseUntil, now.plusSeconds(DEFAULT_LEASE_SECONDS))
                        .set(WfControlledActionEntity::getExternalMessage, safeStr(result.message()))
                        .set(WfControlledActionEntity::getUpdatedAt, now));
                return ControlledActionStatus.ACCEPTED;
            }
            default -> {
                // 连续查证 UNKNOWN 达阈值后转入 RESULT_UNKNOWN 移交人工对账，避免无限轮询
                int attempts = (action.getAttemptCount() != null ? action.getAttemptCount() : 0) + 1;
                if (attempts >= MAX_VERIFY_UNKNOWN_ATTEMPTS) {
                    String assignee = action.getReconcileAssignee() != null && !action.getReconcileAssignee().isBlank()
                            ? action.getReconcileAssignee()
                            : "reconcile-admin";
                    actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getId, action.getId())
                            .set(WfControlledActionEntity::getStatus, ControlledActionStatus.RESULT_UNKNOWN.name())
                            .set(WfControlledActionEntity::getAttemptCount, attempts)
                            .set(WfControlledActionEntity::getReconcileAssignee, assignee)
                            .set(WfControlledActionEntity::getExternalMessage,
                                    "连续查证外部结果未知，已停止自动重试并移交对账：" + safeStr(result.message()))
                            .set(WfControlledActionEntity::getUpdatedAt, now));
                    return ControlledActionStatus.RESULT_UNKNOWN;
                }
                actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getId, action.getId())
                        .set(WfControlledActionEntity::getAttemptCount, attempts)
                        .set(WfControlledActionEntity::getLeaseOwner, workerId)
                        .set(WfControlledActionEntity::getLeaseUntil, now.plusSeconds(DEFAULT_LEASE_SECONDS))
                        .set(WfControlledActionEntity::getExternalMessage, safeStr(result.message()))
                        .set(WfControlledActionEntity::getUpdatedAt, now));
                return parseStatus(action.getStatus());
            }
        }
    }

    /**
     * 将受控动作单调置为已确认生效终态，并在同事务幂等写入本地回写 Outbox 及补记 Trace 回执。
     *
     * @param action       受控动作实体
     * @param targetStatus 目标生效终态（CONFIRMED 或 RECONCILED_CONFIRMED）
     * @param receiptId    外部回执号
     * @param message      外部或人工确认说明
     */
    private void confirmEffectiveAndEnqueueOutbox(
            WfControlledActionEntity action,
            ControlledActionStatus targetStatus,
            String receiptId,
            String message
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        // 单调终态保护：仅当动作尚未进入任何终态时才允许推进，防止并发重复覆写
        actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, action.getId())
                .notIn(WfControlledActionEntity::getStatus, List.of(
                        ControlledActionStatus.CONFIRMED.name(),
                        ControlledActionStatus.RECONCILED_CONFIRMED.name(),
                        ControlledActionStatus.REJECTED.name(),
                        ControlledActionStatus.RECONCILED_FAILED.name()))
                .set(WfControlledActionEntity::getStatus, targetStatus.name())
                .set(WfControlledActionEntity::getExternalReceiptId, receiptId)
                .set(WfControlledActionEntity::getExternalMessage, message)
                .set(WfControlledActionEntity::getUpdatedAt, now));

        WfOutboxEventEntity outbox = new WfOutboxEventEntity();
        outbox.setId(UuidV7Util.nextId());
        outbox.setTenantId(action.getTenantId());
        outbox.setActionId(action.getId());
        outbox.setInstanceId(action.getInstanceId());
        outbox.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
        outbox.setDedupKey("wb:" + action.getId());
        outbox.setPayloadJson(writeJsonSafe(Map.of(
                "actionId", action.getId().toString(),
                "actionCode", safeStr(action.getActionCode()),
                "bizObjectId", safeStr(action.getBizObjectId()),
                "externalReceiptId", receiptId
        )));
        outbox.setStatus(WorkflowOutboxStatus.PENDING.name());
        outbox.setRetryCount(0);
        outbox.setNextRetryAt(now);
        outbox.setCreatedAt(now);
        outbox.setUpdatedAt(now);
        outboxMapper.insertIgnoreConflict(outbox);

        // Wave 1 G3：受控动作确认生效后事后补记 Trace 的 actionId 与 externalReceiptId 关联
        patchTraceReceiptSafe(action, receiptId);
    }

    /**
     * 安全补记控制面 Trace 的外部回执号，远程调用失败时自动转入 Outbox 异步补偿重试。
     *
     * @param action    受控动作实体
     * @param receiptId 外部回执号
     */
    private void patchTraceReceiptSafe(WfControlledActionEntity action, String receiptId) {
        if (releaseBundleClient == null || action == null || receiptId == null || receiptId.isBlank()) {
            return;
        }
        // P1：先解析并固定原始 traceId，确保远程调用抛异常入队 Outbox 时完整保留原始 traceId 而不被推导值替换
        String resolvedTraceId = resolveTraceIdForAction(action);
        if (resolvedTraceId.isBlank()) {
            return;
        }
        WorkflowTraceReceiptPatchRequest patchReq = new WorkflowTraceReceiptPatchRequest(
                action.getTenantId(),
                resolvedTraceId,
                action.getId(),
                receiptId
        );
        try {
            R<Void> resp = releaseBundleClient.patchTraceReceipt(patchReq);
            if (resp == null || resp.code() != 0) {
                enqueueTraceReceiptOutbox(action, patchReq,
                        resp != null && resp.message() != null ? resp.message() : "远程补写 Trace 回执返回非 0 响应");
            }
        } catch (Exception ex) {
            log.warn("补记受控动作 {} 的 Trace 外部回执失败（traceId={}），已转入 Outbox 异步重试，原因：{}",
                    action.getId(), resolvedTraceId, ex.getMessage());
            enqueueTraceReceiptOutbox(action, patchReq, ex.getMessage());
        }
    }

    /**
     * 解析受控动作关联的 Trace ID（优先从流程实例冻结依赖读取，缺失时按实例或动作 ID 派生）。
     *
     * @param action 受控动作实体
     * @return 解析得到的 Trace ID
     */
    private String resolveTraceIdForAction(WfControlledActionEntity action) {
        if (action.getInstanceId() != null) {
            try {
                WfInstanceEntity inst = instanceMapper.selectById(action.getInstanceId());
                if (inst != null && inst.getFrozenDependencies() != null && !inst.getFrozenDependencies().isBlank()) {
                    Map<String, Object> frozen = parseJsonMap(inst.getFrozenDependencies());
                    Object rawTrace = frozen.get("traceId");
                    if (rawTrace != null && !String.valueOf(rawTrace).isBlank()) {
                        return String.valueOf(rawTrace).trim();
                    }
                }
            } catch (Exception ex) {
                log.warn("从流程实例 {} 读取 traceId 失败，原因：{}", action.getInstanceId(), ex.getMessage());
            }
            return "wf-" + action.getInstanceId();
        }
        return action.getId() != null ? action.getId().toString() : "";
    }

    /**
     * 将 Trace 回执补写请求写入持久化 Outbox 表等待后续补偿重试。
     *
     * @param action   受控动作实体
     * @param patchReq Trace 回执补写请求
     * @param errorMsg 首次调用失败原因
     */
    private void enqueueTraceReceiptOutbox(
            WfControlledActionEntity action,
            WorkflowTraceReceiptPatchRequest patchReq,
            String errorMsg
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        WfOutboxEventEntity traceOutbox = new WfOutboxEventEntity();
        traceOutbox.setId(UuidV7Util.nextId());
        traceOutbox.setTenantId(action.getTenantId());
        traceOutbox.setActionId(action.getId());
        traceOutbox.setInstanceId(action.getInstanceId());
        traceOutbox.setEventType(WorkflowOutboxEventType.TRACE_RECEIPT_PATCH.name());
        traceOutbox.setDedupKey("trace:receipt:" + action.getId());
        traceOutbox.setPayloadJson(writeJsonSafe(patchReq));
        traceOutbox.setStatus(WorkflowOutboxStatus.PENDING.name());
        traceOutbox.setRetryCount(0);
        traceOutbox.setNextRetryAt(now.plusSeconds(10));
        traceOutbox.setLastError(errorMsg);
        traceOutbox.setCreatedAt(now);
        traceOutbox.setUpdatedAt(now);
        outboxMapper.insertIgnoreConflict(traceOutbox);
    }

    /**
     * 处理 Trace 启动登记或回执补写的 Outbox 异步补偿事件。
     *
     * @param event 已加锁的 Outbox 事件记录
     * @return 同步成功返回 {@code true}，失败并已安排重试或置失败返回 {@code false}
     */
    private boolean processTraceSyncOutboxEvent(WfOutboxEventEntity event) {
        OffsetDateTime now = OffsetDateTime.now();
        if (releaseBundleClient == null) {
            scheduleTraceOutboxRetry(event, "WorkflowReleaseBundleClient 未装配", now);
            return false;
        }
        try {
            R<Void> resp;
            if (WorkflowOutboxEventType.TRACE_START_SYNC.name().equals(event.getEventType())) {
                WorkflowTraceStartRequest req = objectMapper.readValue(
                        event.getPayloadJson(), WorkflowTraceStartRequest.class);
                resp = releaseBundleClient.registerTraceStart(req);
            } else {
                WorkflowTraceReceiptPatchRequest req = objectMapper.readValue(
                        event.getPayloadJson(), WorkflowTraceReceiptPatchRequest.class);
                resp = releaseBundleClient.patchTraceReceipt(req);
            }
            if (resp != null && resp.code() == 0) {
                outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                        .eq(WfOutboxEventEntity::getId, event.getId())
                        .set(WfOutboxEventEntity::getStatus, WorkflowOutboxStatus.DONE.name())
                        .set(WfOutboxEventEntity::getLastError, null)
                        .set(WfOutboxEventEntity::getUpdatedAt, now));
                return true;
            }
            scheduleTraceOutboxRetry(event,
                    resp != null && resp.message() != null ? resp.message() : "远程 Trace 同步返回非 0 响应", now);
            return false;
        } catch (Exception ex) {
            scheduleTraceOutboxRetry(event, ex.getMessage(), now);
            return false;
        }
    }

    /**
     * 按指数退避策略安排 Trace 同步 Outbox 的下次重试，达到上限后标记为 FAILED。
     *
     * @param event    Outbox 事件记录
     * @param errorMsg 本次失败原因
     * @param now      当前时间
     */
    private void scheduleTraceOutboxRetry(WfOutboxEventEntity event, String errorMsg, OffsetDateTime now) {
        int nextRetry = (event.getRetryCount() != null ? event.getRetryCount() : 0) + 1;
        if (nextRetry >= MAX_OUTBOX_RETRIES) {
            markOutboxFailed(event, errorMsg);
            return;
        }
        long backoffSec = Math.min(300L, 10L * (1L << Math.min(nextRetry, 5)));
        outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                .eq(WfOutboxEventEntity::getId, event.getId())
                .set(WfOutboxEventEntity::getRetryCount, nextRetry)
                .set(WfOutboxEventEntity::getNextRetryAt, now.plusSeconds(backoffSec))
                .set(WfOutboxEventEntity::getLastError, errorMsg)
                .set(WfOutboxEventEntity::getUpdatedAt, now));
    }

    /**
     * 判断流程实例是否已进入不可再执行外部动作的关闭终态。
     *
     * @param status 流程实例状态
     * @return 已关闭返回 {@code true}
     */
    private boolean isInstanceClosedForExecution(String status) {
        return WorkflowInstanceStatus.CANCELLED.name().equals(status)
                || WorkflowInstanceStatus.REJECTED.name().equals(status)
                || WorkflowInstanceStatus.FAILED.name().equals(status)
                || WorkflowInstanceStatus.COMPLETED.name().equals(status);
    }

    /**
     * 将受控动作单调置为拒绝终态，并通知流程引擎收敛该动作节点为失败。
     *
     * @param action       受控动作实体
     * @param targetStatus 目标拒绝终态（REJECTED 或 RECONCILED_FAILED）
     * @param reason       拒绝原因
     */
    private void confirmRejectedAndFailFlow(
            WfControlledActionEntity action,
            ControlledActionStatus targetStatus,
            String reason
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, action.getId())
                .notIn(WfControlledActionEntity::getStatus, List.of(
                        ControlledActionStatus.CONFIRMED.name(),
                        ControlledActionStatus.RECONCILED_CONFIRMED.name(),
                        ControlledActionStatus.REJECTED.name(),
                        ControlledActionStatus.RECONCILED_FAILED.name()))
                .set(WfControlledActionEntity::getStatus, targetStatus.name())
                .set(WfControlledActionEntity::getExternalMessage, reason)
                .set(WfControlledActionEntity::getUpdatedAt, now));
        resumeWorkflowForAction(action, false, reason, Map.of());
    }

    /**
     * 加锁加载实例与流程图并唤醒流程引擎从受控动作节点继续执行或收敛失败。
     *
     * @param action    受控动作实体
     * @param succeeded 动作是否确认生效且完成回写
     * @param message   结果说明
     * @param output    写回节点的输出载荷
     */
    private void resumeWorkflowForAction(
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
     * 将 Outbox 事件标记为 FAILED 并记录最后一次错误信息。
     *
     * @param event    Outbox 事件记录
     * @param errorMsg 错误信息
     */
    private void markOutboxFailed(WfOutboxEventEntity event, String errorMsg) {
        outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                .eq(WfOutboxEventEntity::getId, event.getId())
                .set(WfOutboxEventEntity::getStatus, WorkflowOutboxStatus.FAILED.name())
                .set(WfOutboxEventEntity::getLastError, errorMsg)
                .set(WfOutboxEventEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 安全解析受控动作状态枚举，解析失败时回退为 PENDING_APPROVAL。
     *
     * @param raw 原始状态字符串
     * @return 受控动作状态枚举
     */
    private ControlledActionStatus parseStatus(String raw) {
        try {
            return ControlledActionStatus.valueOf(raw);
        } catch (Exception ex) {
            return ControlledActionStatus.PENDING_APPROVAL;
        }
    }

    /**
     * 从外部调用响应的提取字段或原始响应体中提取大写业务状态码。
     *
     * @param extracted 已提取字段映射
     * @param rawBody   原始响应体 JSON
     * @return 大写业务状态字符串（未找到返回空字符串）
     */
    private String extractBusinessStatus(Map<String, Object> extracted, String rawBody) {
        for (String key : List.of("status", "actionStatus", "resultStatus", "state")) {
            Object val = extracted.get(key);
            if (val != null && !String.valueOf(val).isBlank()) {
                return String.valueOf(val).trim().toUpperCase(java.util.Locale.ROOT);
            }
        }
        if (rawBody != null && !rawBody.isBlank()) {
            Map<String, Object> bodyMap = parseJsonMap(rawBody);
            for (String key : List.of("status", "actionStatus", "resultStatus", "state")) {
                Object val = bodyMap.get(key);
                if (val != null && !String.valueOf(val).isBlank()) {
                    return String.valueOf(val).trim().toUpperCase(java.util.Locale.ROOT);
                }
            }
        }
        return "";
    }

    /**
     * 判断外部返回的业务状态是否为明确生效终态。
     *
     * @param status 大写业务状态
     * @return 为生效终态返回 {@code true}
     */
    private boolean isTerminalEffectiveStatus(String status) {
        return "CONFIRMED".equals(status)
                || "CONFIRMED_EFFECTIVE".equals(status)
                || "EFFECTIVE".equals(status)
                || "SUCCEEDED".equals(status)
                || "SUCCESS".equals(status);
    }

    /**
     * 判断外部返回的业务状态是否为明确拒绝终态。
     *
     * @param status 大写业务状态
     * @return 为拒绝终态返回 {@code true}
     */
    private boolean isTerminalRejectedStatus(String status) {
        return "REJECTED".equals(status)
                || "CONFIRMED_REJECTED".equals(status)
                || "FINAL_REJECTED".equals(status)
                || "FAILED_FINAL".equals(status);
    }

    /**
     * 从外部调用响应的提取字段或原始响应体中提取外部回执号。
     *
     * @param extracted 已提取字段映射
     * @param rawBody   原始响应体 JSON
     * @return 外部回执号（未找到返回空字符串）
     */
    private String extractReceiptId(Map<String, Object> extracted, String rawBody) {
        for (String key : List.of("receiptId", "externalReceiptId", "orderChangeId", "txId", "id")) {
            Object val = extracted.get(key);
            if (val != null && !String.valueOf(val).isBlank()) {
                return String.valueOf(val).trim();
            }
        }
        if (rawBody != null && !rawBody.isBlank()) {
            Map<String, Object> bodyMap = parseJsonMap(rawBody);
            for (String key : List.of("receiptId", "externalReceiptId", "orderChangeId", "txId")) {
                Object val = bodyMap.get(key);
                if (val != null && !String.valueOf(val).isBlank()) {
                    return String.valueOf(val).trim();
                }
            }
        }
        return "";
    }

    /**
     * 将 JSON 字符串安全解析为键值映射，解析失败时返回空映射。
     *
     * @param json JSON 字符串
     * @return 键值映射
     */
    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            return parsed != null ? parsed : Map.of();
        } catch (Exception ex) {
            return Map.of();
        }
    }

    /**
     * 将对象安全序列化为 JSON 字符串，失败时回退为 {@code "{}"}。
     *
     * @param obj 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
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

    /**
     * 空值安全转换，返回非空字符串。
     *
     * @param s 原始字符串
     * @return 非空字符串
     */
    private String safeStr(String s) {
        return s != null ? s : "";
    }
}
