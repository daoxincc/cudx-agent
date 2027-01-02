package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.dto.ReconcileActionRequest;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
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
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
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

    /** 单调终态保护状态集合 */
    private static final List<String> TERMINAL_STATUS_NAMES = List.of(
            ControlledActionStatus.CONFIRMED.name(),
            ControlledActionStatus.RECONCILED_CONFIRMED.name(),
            ControlledActionStatus.REJECTED.name(),
            ControlledActionStatus.RECONCILED_FAILED.name()
    );

    private final WfControlledActionMapper actionMapper;
    private final WfInstanceMapper instanceMapper;
    private final ControlledActionExecutionGuard executionGuard;
    private final ExternalResultQueryPort resultQueryPort;
    private final TransactionTemplate requiresNewTxTemplate;
    private final ControlledActionExternalResponseSupport responseSupport;
    private final ControlledActionTraceSyncSupport traceSyncSupport;
    private final ControlledActionWritebackRecoverySupport writebackRecoverySupport;
    private WfNodeExecutionMapper nodeExecutionMapper;

    /**
     * 可选注入节点执行记录 Mapper，用于在认领前校验绑定节点是否已被驳回或取消。
     *
     * @param nodeExecutionMapper 节点执行记录数据访问器
     */
    @Autowired(required = false)
    public void setNodeExecutionMapper(WfNodeExecutionMapper nodeExecutionMapper) {
        this.nodeExecutionMapper = nodeExecutionMapper;
    }

    /**
     * 构造受控外部动作协调器（精简参数重载）。
     *
     * @param actionMapper          受控动作数据访问器
     * @param outboxMapper          Outbox 事件数据访问器
     * @param writebackLedgerMapper 本地回写防重账本数据访问器
     * @param instanceMapper        流程实例数据访问器
     * @param versionMapper         流程定义版本数据访问器
     * @param workflowEngine        工作流引擎
     * @param executionGuard        执行前复核与调用守卫
     * @param resultQueryPort       外部结果查证端口
     * @param objectMapper          JSON 序列化与反序列化器
     */
    public WorkflowControlledActionCoordinator(
            WfControlledActionMapper actionMapper, WfOutboxEventMapper outboxMapper,
            WfActionWritebackLedgerMapper writebackLedgerMapper, WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper versionMapper, WorkflowEngine workflowEngine,
            ControlledActionExecutionGuard executionGuard, ExternalResultQueryPort resultQueryPort,
            ObjectMapper objectMapper) {
        this(actionMapper, outboxMapper, writebackLedgerMapper, instanceMapper, versionMapper,
                workflowEngine, executionGuard, resultQueryPort, null, null, null, objectMapper);
    }

    /**
     * 构造受控外部动作协调器（含回写处理器与事务管理器重载）。
     *
     * @param actionMapper          受控动作数据访问器
     * @param outboxMapper          Outbox 事件数据访问器
     * @param writebackLedgerMapper 本地回写防重账本数据访问器
     * @param instanceMapper        流程实例数据访问器
     * @param versionMapper         流程定义版本数据访问器
     * @param workflowEngine        工作流引擎
     * @param executionGuard        执行前复核与调用守卫
     * @param resultQueryPort       外部结果查证端口
     * @param writebackHandler      本地业务回写处理器
     * @param transactionManager    平台事务管理器
     * @param objectMapper          JSON 序列化与反序列化器
     */
    public WorkflowControlledActionCoordinator(
            WfControlledActionMapper actionMapper, WfOutboxEventMapper outboxMapper,
            WfActionWritebackLedgerMapper writebackLedgerMapper, WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper versionMapper, WorkflowEngine workflowEngine,
            ControlledActionExecutionGuard executionGuard, ExternalResultQueryPort resultQueryPort,
            ControlledActionWritebackHandler writebackHandler, PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper) {
        this(actionMapper, outboxMapper, writebackLedgerMapper, instanceMapper, versionMapper,
                workflowEngine, executionGuard, resultQueryPort, writebackHandler, transactionManager, null, objectMapper);
    }

    /**
     * 构造受控外部动作协调器（完整依赖注入构造器）。
     *
     * @param actionMapper          受控动作数据访问器
     * @param outboxMapper          Outbox 事件数据访问器
     * @param writebackLedgerMapper 本地回写防重账本数据访问器
     * @param instanceMapper        流程实例数据访问器
     * @param versionMapper         流程定义版本数据访问器
     * @param workflowEngine        工作流引擎
     * @param executionGuard        执行前复核与调用守卫
     * @param resultQueryPort       外部结果查证端口（可选）
     * @param writebackHandler      本地业务回写处理器（可选）
     * @param transactionManager    平台事务管理器（可选）
     * @param releaseBundleClient   控制面发布包与 Trace 客户端（可选）
     * @param objectMapper          JSON 序列化与反序列化器
     */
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
        this.instanceMapper = instanceMapper;
        this.executionGuard = executionGuard;
        this.resultQueryPort = resultQueryPort != null ? resultQueryPort : ExternalResultQueryPort.DEFAULT_UNKNOWN;
        if (transactionManager != null) {
            TransactionTemplate tpl = new TransactionTemplate(transactionManager);
            tpl.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.requiresNewTxTemplate = tpl;
        } else {
            this.requiresNewTxTemplate = null;
        }
        this.responseSupport = new ControlledActionExternalResponseSupport(objectMapper);
        this.traceSyncSupport = new ControlledActionTraceSyncSupport(
                outboxMapper, instanceMapper, releaseBundleClient, objectMapper, responseSupport, MAX_OUTBOX_RETRIES);
        this.writebackRecoverySupport = new ControlledActionWritebackRecoverySupport(
                actionMapper, outboxMapper, writebackLedgerMapper, instanceMapper, versionMapper,
                workflowEngine, writebackHandler, () -> this.nodeExecutionMapper,
                responseSupport, traceSyncSupport, this.requiresNewTxTemplate, MAX_OUTBOX_RETRIES);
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
                if (inst != null && responseSupport.isInstanceClosedForExecution(inst.getStatus())) {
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
        Map<String, Object> params = responseSupport.parseJsonMap(claimed.getNormalizedParams());
        IntegrationInvokeResponse resp;
        try {
            resp = executionGuard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                    actionId, claimed.getStarterId(), params, claimed.getBizObjectVersion()));
        } catch (BusinessException ex) {
            if (ex.getCode() == 403 || ex.getCode() == 409) {
                // 本地复核未通过，已由 executionGuard 置为 PRECHECK_FAILED，在独立事务内收敛流程失败
                runInNewTx(() -> {
                    writebackRecoverySupport.resumeWorkflowForAction(claimed, false, ex.getMessage(), Map.of());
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
        ControlledActionExternalResponseSupport.SyncInvokeOutcome outcome =
                responseSupport.classifySyncInvokeResponse(resp);
        runInNewTx(() -> {
            if (claimed.getInstanceId() != null) {
                instanceMapper.lockInstanceExclusive(claimed.getInstanceId());
            }
            WfControlledActionEntity locked = actionMapper.lockByIdForUpdate(actionId);
            if (locked == null || responseSupport.parseStatus(locked.getStatus()).isTerminal()) {
                return null;
            }
            switch (outcome.type()) {
                case CONFIRMED -> confirmEffectiveAndEnqueueOutbox(
                        locked, ControlledActionStatus.CONFIRMED, outcome.receiptId(), outcome.message());
                case ACCEPTED -> actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getId, actionId)
                        .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.EXECUTING.name())
                        .set(WfControlledActionEntity::getStatus, ControlledActionStatus.ACCEPTED.name())
                        .set(WfControlledActionEntity::getExternalMessage, outcome.message())
                        .set(WfControlledActionEntity::getUpdatedAt, OffsetDateTime.now()));
                case REJECTED -> confirmRejectedAndFailFlow(locked, ControlledActionStatus.REJECTED, outcome.message());
                case KEEP_EXECUTING -> {
                    // 5xx / 0（超时断连）：保留已提交的 EXECUTING 待租约过期后核对外部真实结果
                }
            }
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
        ControlledActionStatus preStatus = responseSupport.parseStatus(snapshot.getStatus());
        if (shouldSkipExternalRecovery(preStatus, snapshot)) {
            return preStatus;
        }

        // 在事务外查询外部真实结果，避免持行锁阻塞数据库长连接
        ExternalResultQueryPort.QueryResult finalQueryResult = validateExternalResult(resultQueryPort.queryResult(snapshot));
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
            ControlledActionStatus current = responseSupport.parseStatus(action.getStatus());
            if (shouldSkipExternalRecovery(current, action)) {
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
        WfControlledActionEntity action = lockInstanceAndActionForUpdate(actionId);
        ControlledActionStatus current = responseSupport.parseStatus(action.getStatus());
        ExternalResultQueryPort.QueryResult result = validateExternalResult(callbackResult);
        // 只有主动查证才能消耗查证次数，重复或不完整的通知不能触发人工移交。
        if (result.outcome() == ExternalResultQueryPort.Outcome.UNKNOWN) {
            return current;
        }
        // 转人工后只接受有明确结论的回调，旧受理通知和未知结果不能重启自动查证。
        boolean definitive = result.outcome() == ExternalResultQueryPort.Outcome.CONFIRMED_EFFECTIVE
                || result.outcome() == ExternalResultQueryPort.Outcome.CONFIRMED_REJECTED;
        if (!awaitsExternalResult(current) && !(current == ControlledActionStatus.RESULT_UNKNOWN && definitive)) {
            return current;
        }
        return applyExternalOutcomeLocked(action, result, "callback");
    }

    /**
     * 判断动作是否已进入执行阶段且仍在等待外部结果。
     *
     * @param status 当前动作状态
     * @return 是否可自动查证
     */
    private boolean awaitsExternalResult(ControlledActionStatus status) {
        return status == ControlledActionStatus.EXECUTING || status == ControlledActionStatus.ACCEPTED;
    }

    /**
     * 统一校验查证与回调证据，缺少真实回执时不得确认生效。
     *
     * @param result 外部返回的核对结论
     * @return 可用于状态流转的核对结论
     */
    private ExternalResultQueryPort.QueryResult validateExternalResult(ExternalResultQueryPort.QueryResult result) {
        if (result == null || result.outcome() == null) {
            return ExternalResultQueryPort.QueryResult.unknown("外部结果核对返回空响应");
        }
        if (result.outcome() == ExternalResultQueryPort.Outcome.CONFIRMED_EFFECTIVE
                && (result.externalReceiptId() == null || result.externalReceiptId().isBlank())) {
            return ExternalResultQueryPort.QueryResult.unknown("外部结果缺少生效回执号");
        }
        return result;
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
        WfControlledActionEntity action = lockInstanceAndActionForUpdate(actionId);
        ControlledActionStatus current = responseSupport.parseStatus(action.getStatus());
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
        if (!assigned.isEmpty() && !responseSupport.hasReconcilePermission(assigned, operator, UserContextHolder.get())) {
            // 仅指定对账人（{0}）或管理员有权裁决该受控动作
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECONCILE_ASSIGNEE_FORBIDDEN, assigned);
        }
        String decision = req.decision().trim().toUpperCase(Locale.ROOT);
        ControlledActionStatus targetStatus = responseSupport.parseReconcileTargetStatus(decision);
        if (targetStatus == ControlledActionStatus.RECONCILED_CONFIRMED) {
            if (req.externalReceiptId() == null || req.externalReceiptId().isBlank()) {
                // 裁决为外部已生效时必须提供外部回执号
                throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECONCILE_RECEIPT_REQUIRED);
            }
            confirmEffectiveAndEnqueueOutbox(action, ControlledActionStatus.RECONCILED_CONFIRMED,
                    req.externalReceiptId().trim(),
                    "人工对账裁决生效（operator=" + operator + "）：" + responseSupport.safeStr(req.comment()));
        } else if (targetStatus == ControlledActionStatus.RECONCILED_FAILED) {
            confirmRejectedAndFailFlow(action, ControlledActionStatus.RECONCILED_FAILED,
                    "人工对账裁决未生效（operator=" + operator + "）：" + responseSupport.safeStr(req.comment()));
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
        return writebackRecoverySupport.processOutboxEvent(outboxId);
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
        writebackRecoverySupport.deferOutboxForReconciliation(outboxId, reason);
    }

    /**
     * 记录 Outbox 回写失败并在重试耗尽时收敛动作与流程实例为 FAILED。
     *
     * @param outboxId Outbox 事件 ID
     * @param errorMsg 失败原因
     */
    @Transactional(rollbackFor = Exception.class)
    public void recordOutboxFailure(UUID outboxId, String errorMsg) {
        writebackRecoverySupport.recordOutboxFailure(outboxId, errorMsg);
    }

    /**
     * 幂等续跑已完成回写但尚未推进的受控动作（覆盖“续跑已认领、引擎未推进前宕机”恢复窗口）。
     *
     * @param actionId 受控动作 ID
     */
    @Transactional(rollbackFor = Exception.class)
    public void resumeActionIfWritebackDone(UUID actionId) {
        writebackRecoverySupport.resumeActionIfWritebackDone(actionId);
    }

    /**
     * 针对外部已确认生效但本地回写重试耗尽（WRITEBACK_FAILED）的受控动作，在不重发外部写请求的前提下恢复并重试本地回写。
     *
     * @param actionId 受控动作 ID
     * @param operator 操作人标识
     * @return 恢复后的受控动作实体
     */
    public WfControlledActionEntity retryFailedWriteback(UUID actionId, String operator) {
        return writebackRecoverySupport.retryFailedWriteback(actionId, operator);
    }

    /**
     * 判断动作当前状态与租约是否无需执行外部核对恢复（已终结、已转人工对账或租约尚未过期）。
     *
     * @param status 当前动作状态
     * @param action 受控动作实体
     * @return 应跳过恢复返回 {@code true}
     */
    private boolean shouldSkipExternalRecovery(ControlledActionStatus status, WfControlledActionEntity action) {
        if (!awaitsExternalResult(status)) {
            return true;
        }
        return status == ControlledActionStatus.EXECUTING
                && action.getLeaseUntil() != null
                && action.getLeaseUntil().isAfter(OffsetDateTime.now());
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
                String receiptId = result.externalReceiptId().trim();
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
                        .set(WfControlledActionEntity::getExternalMessage, responseSupport.safeStr(result.message()))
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
                                    "连续查证外部结果未知，已停止自动重试并移交对账：" + responseSupport.safeStr(result.message()))
                            .set(WfControlledActionEntity::getUpdatedAt, now));
                    return ControlledActionStatus.RESULT_UNKNOWN;
                }
                actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getId, action.getId())
                        .set(WfControlledActionEntity::getAttemptCount, attempts)
                        .set(WfControlledActionEntity::getLeaseOwner, workerId)
                        .set(WfControlledActionEntity::getLeaseUntil, now.plusSeconds(DEFAULT_LEASE_SECONDS))
                        .set(WfControlledActionEntity::getExternalMessage, responseSupport.safeStr(result.message()))
                        .set(WfControlledActionEntity::getUpdatedAt, now));
                return responseSupport.parseStatus(action.getStatus());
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
                .notIn(WfControlledActionEntity::getStatus, TERMINAL_STATUS_NAMES)
                .set(WfControlledActionEntity::getStatus, targetStatus.name())
                .set(WfControlledActionEntity::getExternalReceiptId, receiptId)
                .set(WfControlledActionEntity::getExternalMessage, message)
                .set(WfControlledActionEntity::getUpdatedAt, now));

        writebackRecoverySupport.enqueueWritebackOutbox(action, receiptId, now);

        // Wave 1 G3：受控动作确认生效后事后补记 Trace 的 actionId 与 externalReceiptId 关联
        traceSyncSupport.patchTraceReceiptSafe(action, receiptId);
    }

    /**
     * 按全局锁顺序（wf_instance -> wf_controlled_action）加行锁加载受控动作，不存在时抛出业务异常。
     *
     * @param actionId 受控动作 ID
     * @return 已加行锁的受控动作实体
     */
    private WfControlledActionEntity lockInstanceAndActionForUpdate(UUID actionId) {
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
        return action;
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
                .notIn(WfControlledActionEntity::getStatus, TERMINAL_STATUS_NAMES)
                .set(WfControlledActionEntity::getStatus, targetStatus.name())
                .set(WfControlledActionEntity::getExternalMessage, reason)
                .set(WfControlledActionEntity::getUpdatedAt, now));
        writebackRecoverySupport.resumeWorkflowForAction(action, false, reason, Map.of());
    }

    /**
     * 查询当前登录用户有权访问的单条受控动作详情（校验租户与数据权限范围）。
     *
     * @param user     当前已认证用户上下文
     * @param actionId 受控动作 ID
     * @return 校验通过的受控动作实体
     */
    public WfControlledActionEntity getAuthorizedAction(UserContext user, UUID actionId) {
        WfControlledActionEntity action = actionMapper.selectById(actionId);
        if (action == null || user == null || !user.tenantId().equals(action.getTenantId())) {
            // 受控动作不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(action.getOrgId(), action.getStarterId());
        return action;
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
