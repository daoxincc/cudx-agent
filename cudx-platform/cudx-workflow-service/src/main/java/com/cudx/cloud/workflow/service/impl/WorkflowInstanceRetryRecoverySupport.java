package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 失败流程实例增量重试恢复协作者。
 * <p>
 * 负责在已开启事务的上下文中按固定锁序校验受控外部动作安全性、恢复已确认生效兄弟分支的执行结果、
 * 聚合待补跑节点集合并驱动流程引擎精准增量重试。
 */
@Slf4j
final class WorkflowInstanceRetryRecoverySupport {

    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=" + PgJsonbStringTypeHandler.class.getName();

    private final WfDefinitionVersionMapper versionMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WorkflowEngine workflowEngine;
    private final ObjectMapper objectMapper;
    private final WfControlledActionMapper controlledActionMapper;

    /**
     * 构造失败流程实例增量重试恢复协作者。
     *
     * @param versionMapper          流程定义版本数据访问器
     * @param instanceMapper         流程实例数据访问器
     * @param nodeExecutionMapper    节点执行记录数据访问器
     * @param workflowEngine         流程执行引擎
     * @param objectMapper           JSON 序列化与反序列化器
     * @param controlledActionMapper 受控外部动作数据访问器（可选）
     */
    WorkflowInstanceRetryRecoverySupport(
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WorkflowEngine workflowEngine,
            ObjectMapper objectMapper,
            WfControlledActionMapper controlledActionMapper
    ) {
        this.versionMapper = versionMapper;
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.workflowEngine = workflowEngine;
        this.objectMapper = objectMapper;
        this.controlledActionMapper = controlledActionMapper;
    }

    /**
     * 执行失败流程实例的增量重试恢复，需由调用方在事务边界内调用。
     *
     * @param user       当前登录用户上下文
     * @param instanceId 待重试的流程实例 ID
     * @return 重试推进后的最新流程实例实体
     */
    WfInstanceEntity retryFailedInstance(UserContext user, UUID instanceId) {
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
        boolean isStarter = user != null && user.userId() != null && user.userId().equals(instance.getStarterId());
        if (!isStarter && !isAdmin(user)) {
            DataScopeValidator.assertCanAccess(user, instance.getOrgId(), instance.getStarterId());
        }
        if (!WorkflowInstanceStatus.FAILED.name().equals(instance.getStatus())) {
            // 仅执行失败（FAILED）状态的流程实例支持重试
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_RETRY_ONLY_FAILED);
        }
        List<WfNodeExecutionEntity> failedExecs = nodeExecutionMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.FAILED.name())
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        ).getRecords();
        WfNodeExecutionEntity failedExec = failedExecs.isEmpty() ? null : failedExecs.get(0);
        if (failedExec == null) {
            // 未找到可重试的失败节点记录
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NO_RETRYABLE_NODE);
        }

        WfDefinitionVersionEntity version = loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        List<WfControlledActionEntity> lockedActions =
                assertControlledActionsSafeForRetry(instanceId, failedExec.getId());
        List<String> retryNodeIds = buildIncrementalRetryNodeIds(
                new RetryRecoveryInput(instance, graph, failedExec, lockedActions));
        if (retryNodeIds.size() == 1) {
            workflowEngine.jumpToNode(instance, graph, retryNodeIds.get(0));
        } else {
            workflowEngine.jumpToNodes(instance, graph, retryNodeIds);
        }
        return instanceMapper.selectById(instanceId);
    }

    /**
     * 增量重试恢复上下文输入。
     *
     * @param instance      待重试的流程实例实体
     * @param graph         流程 DAG 图
     * @param failedExec    最近一次失败节点执行记录
     * @param lockedActions 已加行锁的同实例受控外部动作列表
     */
    private record RetryRecoveryInput(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            WfNodeExecutionEntity failedExec,
            List<WfControlledActionEntity> lockedActions
    ) {}

    /**
     * 失败重试前按全局锁序检查同实例受控外部动作状态：
     * <ul>
     *   <li>若存在在途或结果未明动作（EXECUTING/ACCEPTED/RESULT_UNKNOWN），一律禁止重试；</li>
     *   <li>若待重试的失败节点本身已绑定确认生效的外部动作，或同实例存在已确认生效但本地回写尚未完成（非 DONE）的外部动作，
     *       一律禁止直接重试，须先完成或补做本地回写；</li>
     *   <li>对于其他分支已 CONFIRMED + WRITEBACK_DONE 的受控动作，不再阻断重试，由精准增量恢复保留其已生效结果。</li>
     * </ul>
     *
     * @param instanceId            流程实例 ID
     * @param failedNodeExecutionId 待重试的失败节点执行记录 ID
     * @return 已加行锁的同实例受控动作列表
     */
    private List<WfControlledActionEntity> assertControlledActionsSafeForRetry(
            UUID instanceId,
            UUID failedNodeExecutionId
    ) {
        if (controlledActionMapper == null || instanceId == null) {
            return List.of();
        }
        List<WfControlledActionEntity> lockedActions =
                controlledActionMapper.lockAllByInstanceIdForUpdate(instanceId);
        if (lockedActions == null || lockedActions.isEmpty()) {
            return List.of();
        }
        for (WfControlledActionEntity act : lockedActions) {
            String st = act != null ? act.getStatus() : null;
            if (ControlledActionStatus.EXECUTING.name().equals(st)
                    || ControlledActionStatus.ACCEPTED.name().equals(st)
                    || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)) {
                // 当前流程存在执行中或结果待核对的外部受控动作，禁止重试，请先完成核对或人工对账
                throw BusinessException.of(WorkflowErrorCode.INSTANCE_RETRY_BLOCKED_BY_INFLIGHT_ACTION);
            }
            if (ControlledActionStatus.CONFIRMED.name().equals(st)
                    || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st)) {
                boolean isFailedNodeAction = failedNodeExecutionId != null
                        && failedNodeExecutionId.equals(act.getNodeExecutionId());
                boolean writebackDone = ControlledActionWritebackStatus.DONE.name().equals(
                        act.getWritebackStatus());
                if (isFailedNodeAction || !writebackDone) {
                    // 当前并行分支存在已确认生效的外部受控动作，禁止回退分叉节点重跑以防重复写入
                    throw BusinessException.of(WorkflowErrorCode.INSTANCE_RETRY_BLOCKED_BY_CONFIRMED_ACTION);
                }
            }
        }
        return lockedActions;
    }

    /**
     * 构建精准增量重试起点列表：
     * <ol>
     *   <li>以失败节点本身为核心重试起点（不回退重跑已完成的分支，也不重跑已生效的受控动作）；</li>
     *   <li>扫描同实例在本次失败收敛窗口内被连带取消（CANCELLED）的所有非 JOIN 兄弟节点（同时覆盖嵌套并行的内层与外层）：
     *       <ul>
     *         <li>若该兄弟节点已绑定 CONFIRMED + WRITEBACK_DONE 受控动作：将其执行记录恢复为 COMPLETED、
     *             同步回填完成输出（含 actionId / externalReceiptId / writebackStatus）至节点输出与实例变量，
     *             并将其下游加入推进队列；</li>
     *         <li>否则将该兄弟节点本身加入本轮重试起点，一并恢复派单。</li>
     *       </ul>
     *   </li>
     *   <li>合并失败瞬间仍停留在引擎队列中、尚未出队建档的兄弟节点（来自失败节点 {@code output_data.pendingQueueNodeIds}），
     *       确保未启动的并行分支不被遗漏。</li>
     * </ol>
     *
     * @param input 增量重试恢复上下文输入
     * @return 待重新推进的节点 ID 列表
     */
    private List<String> buildIncrementalRetryNodeIds(RetryRecoveryInput input) {
        WfInstanceEntity instance = input.instance();
        UUID instanceId = instance != null ? instance.getId() : null;
        WorkflowGraph graph = input.graph();
        WfNodeExecutionEntity failedExec = input.failedExec();

        Set<String> retryNodeIds = new LinkedHashSet<>();
        if (failedExec.getNodeId() != null && !failedExec.getNodeId().isBlank()) {
            retryNodeIds.add(failedExec.getNodeId());
        }

        // 收集已 CONFIRMED + WRITEBACK_DONE 的动作，按 nodeExecutionId 索引
        Map<UUID, WfControlledActionEntity> doneActionByExecId = new LinkedHashMap<>();
        for (WfControlledActionEntity act : input.lockedActions()) {
            if (act == null || act.getNodeExecutionId() == null) {
                continue;
            }
            boolean confirmed = ControlledActionStatus.CONFIRMED.name().equals(act.getStatus())
                    || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(act.getStatus());
            if (confirmed && ControlledActionWritebackStatus.DONE.name().equals(act.getWritebackStatus())) {
                doneActionByExecId.put(act.getNodeExecutionId(), act);
            }
        }

        Set<String> restoredCompletedNodeIds = new LinkedHashSet<>();
        OffsetDateTime failedAt = failedExec.getFinishedAt();
        if (failedAt != null && instanceId != null) {
            List<WfNodeExecutionEntity> allExecs = nodeExecutionMapper.selectList(
                    new LambdaQueryWrapper<WfNodeExecutionEntity>()
                            .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                            .orderByDesc(WfNodeExecutionEntity::getStartedAt)
                            .orderByDesc(WfNodeExecutionEntity::getId)
            );
            if (allExecs != null && !allExecs.isEmpty()) {
                // 先按 nodeId 取每个节点的最新一条执行记录，彻底屏蔽已被后续 COMPLETED 覆盖的历史 CANCELLED 记录
                Map<String, WfNodeExecutionEntity> latestByNode = new LinkedHashMap<>();
                for (WfNodeExecutionEntity exec : allExecs) {
                    if (exec == null || exec.getNodeId() == null) {
                        continue;
                    }
                    latestByNode.putIfAbsent(exec.getNodeId(), exec);
                }
                // 仅保留最新状态仍为 CANCELLED 且落于本次失败收敛窗口 [failedAt, failedAt + 5s] 内的非 JOIN 兄弟节点
                Map<String, WfNodeExecutionEntity> latestCancelledByNode = new LinkedHashMap<>();
                for (WfNodeExecutionEntity latest : latestByNode.values()) {
                    if (latest.getNodeId().equals(failedExec.getNodeId())) {
                        continue;
                    }
                    if (!WorkflowNodeExecutionStatus.CANCELLED.name().equals(latest.getStatus())) {
                        continue;
                    }
                    OffsetDateTime cancelledAt = latest.getFinishedAt();
                    if (cancelledAt == null
                            || cancelledAt.isBefore(failedAt)
                            || cancelledAt.isAfter(failedAt.plusSeconds(5))) {
                        continue;
                    }
                    WorkflowGraph.WorkflowNode node = graph != null ? graph.findNode(latest.getNodeId()) : null;
                    if (isParallelJoinNode(node)) {
                        continue;
                    }
                    latestCancelledByNode.put(latest.getNodeId(), latest);
                }

                OffsetDateTime now = OffsetDateTime.now();
                Map<String, Object> instanceVariables = null;
                boolean variablesUpdated = false;
                for (WfNodeExecutionEntity cancelled : latestCancelledByNode.values()) {
                    WfControlledActionEntity doneAction = doneActionByExecId.get(cancelled.getId());
                    if (doneAction != null) {
                        // 该分支受控动作已生效且本地回写 DONE：严禁重跑审批或二次外部写入，
                        // 直接恢复节点为 COMPLETED、回填与正常续跑一致的完成输出（含 externalReceiptId）并续推下游
                        Map<String, Object> actionOutput = new LinkedHashMap<>();
                        actionOutput.put("actionId", doneAction.getId().toString());
                        actionOutput.put("externalReceiptId",
                                doneAction.getExternalReceiptId() != null ? doneAction.getExternalReceiptId() : "");
                        actionOutput.put("writebackStatus", ControlledActionWritebackStatus.DONE.name());
                        String actionOutputJson = writeJsonSafe(actionOutput);
                        int restored = nodeExecutionMapper.update(
                                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                                        .eq(WfNodeExecutionEntity::getId, cancelled.getId())
                                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.CANCELLED.name())
                                        .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.COMPLETED.name())
                                        .set(WfNodeExecutionEntity::getOutputData, actionOutputJson,
                                                JSONB_TYPE_HANDLER_MAPPING)
                                        .set(WfNodeExecutionEntity::getFinishedAt, now)
                        );
                        restoredCompletedNodeIds.add(cancelled.getNodeId());
                        if (instanceVariables == null) {
                            instanceVariables = readVariablesMap(instance.getVariables());
                        }
                        instanceVariables.put(cancelled.getNodeId(), actionOutput);
                        if (restored > 0 && graph != null) {
                            WorkflowGraph.WorkflowNode completedNode = graph.findNode(cancelled.getNodeId());
                            workflowEngine.dispatchNodeCompleteListener(
                                    instance, completedNode, cancelled.getId(), instanceVariables);
                        }
                        variablesUpdated = true;
                        if (graph != null) {
                            for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(cancelled.getNodeId(), null)) {
                                if (edge.target() != null && !edge.target().isBlank()) {
                                    retryNodeIds.add(edge.target());
                                }
                            }
                        }
                    } else {
                        // 无已生效外部动作的内/外层被取消兄弟分支：加入本轮重试起点一并恢复派单
                        retryNodeIds.add(cancelled.getNodeId());
                    }
                }
                if (variablesUpdated) {
                    instance.setVariables(writeJsonSafe(instanceVariables));
                }
            }
        }

        // 合并失败瞬间仍停留在引擎队列中、尚未出队的节点（含未启动兄弟分支与已入队的 JOIN 节点）
        for (String queuedNodeId : extractPendingQueueNodeIds(failedExec.getOutputData())) {
            if (queuedNodeId == null || queuedNodeId.isBlank()
                    || restoredCompletedNodeIds.contains(queuedNodeId)) {
                continue;
            }
            retryNodeIds.add(queuedNodeId);
        }
        return new ArrayList<>(retryNodeIds);
    }

    /**
     * 从失败节点输出 JSON 中提取失败瞬间仍停留在引擎队列中尚未出队的节点 ID 列表。
     *
     * @param outputDataJson 失败节点输出 JSON
     * @return 待补跑队列节点 ID 列表
     */
    private List<String> extractPendingQueueNodeIds(String outputDataJson) {
        if (outputDataJson == null || outputDataJson.isBlank()) {
            return List.of();
        }
        try {
            Map<String, Object> outputMap = objectMapper.readValue(
                    outputDataJson, new TypeReference<Map<String, Object>>() {});
            Object raw = outputMap != null ? outputMap.get(WorkflowEngine.OUTPUT_KEY_PENDING_QUEUE_NODES) : null;
            if (!(raw instanceof List<?> list) || list.isEmpty()) {
                return List.of();
            }
            List<String> result = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item != null) {
                    String s = String.valueOf(item).trim();
                    if (!s.isBlank()) {
                        result.add(s);
                    }
                }
            }
            return result;
        } catch (Exception ex) {
            log.debug("从失败节点输出解析 pendingQueueNodeIds 失败，原因：{}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * 将流程实例变量 JSON 安全反序列化为可变有序映射，解析失败时返回空映射。
     *
     * @param variablesJson 实例变量 JSON 字符串
     * @return 变量映射
     */
    private Map<String, Object> readVariablesMap(String variablesJson) {
        if (variablesJson == null || variablesJson.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(
                    variablesJson, new TypeReference<Map<String, Object>>() {});
            return parsed != null ? new LinkedHashMap<>(parsed) : new LinkedHashMap<>();
        } catch (Exception ex) {
            log.debug("解析流程实例变量 JSON 失败，原因：{}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 判断流程节点是否为并行汇聚（PARALLEL JOIN）网关。
     *
     * @param node 流程定义节点
     * @return 为并行汇聚节点返回 {@code true}
     */
    private boolean isParallelJoinNode(WorkflowGraph.WorkflowNode node) {
        if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
            return false;
        }
        return ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.JOIN;
    }

    /**
     * 按流程定义 ID 与版本号加载发布版本快照，不存在时抛出业务异常。
     *
     * @param definitionId 流程定义 ID
     * @param version      版本号
     * @return 流程定义版本快照实体
     */
    private WfDefinitionVersionEntity loadVersion(UUID definitionId, Integer version) {
        WfDefinitionVersionEntity entity = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, definitionId)
                        .eq(WfDefinitionVersionEntity::getVersion, version)
        );
        if (entity == null) {
            // 流程发布版本快照不存在
            throw BusinessException.of(WorkflowErrorCode.VERSION_SNAPSHOT_NOT_FOUND);
        }
        return entity;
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

    /**
     * 将对象安全序列化为 JSON 字符串。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }
}
