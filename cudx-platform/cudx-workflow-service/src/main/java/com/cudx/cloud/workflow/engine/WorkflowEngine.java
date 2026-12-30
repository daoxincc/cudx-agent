package com.cudx.cloud.workflow.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * CUDX 统一 DAG 工作流核心推进引擎。
 * <p>
 * 按有向图拓扑顺序依次调度各 {@link NodeExecutor}，支持自动节点连续推进、人工审批节点挂起与唤醒、
 * 上下文变量持久化以及最大步数防环保护。
 */
@Slf4j
@Component
public class WorkflowEngine {

    private static final int MAX_EXECUTION_STEPS = 50;
    private static final int MAX_EXECUTION_STEPS_HARD_CAP = 2000;
    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=" + PgJsonbStringTypeHandler.class.getName();
    /** 失败节点输出中记录“失败瞬间内存队列中尚未出队的节点 ID 列表”的受保护键名，供增量重试完整恢复前沿。 */
    public static final String OUTPUT_KEY_PENDING_QUEUE_NODES = "pendingQueueNodeIds";

    private static final String JOIN_STATUS_ALREADY_JOINED = "ALREADY_JOINED";

    private final Map<WorkflowNodeType, NodeExecutor> executorMap = new EnumMap<>(WorkflowNodeType.class);
    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WorkflowListenerDispatcher listenerDispatcher;
    private final ObjectMapper objectMapper;
    private WfTaskMapper taskMapper;
    private WfControlledActionMapper controlledActionMapper;

    /** 可选注入审批任务 Mapper，用于实例失败收敛时清理并行分支残留待办。 */
    @Autowired(required = false)
    public void setTaskMapper(WfTaskMapper taskMapper) {
        this.taskMapper = taskMapper;
    }

    /** 可选注入受控动作 Mapper，用于实例失败收敛时取消尚未执行的外部动作。 */
    @Autowired(required = false)
    public void setControlledActionMapper(WfControlledActionMapper controlledActionMapper) {
        this.controlledActionMapper = controlledActionMapper;
    }

    public WorkflowEngine(
            List<NodeExecutor> executors,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WorkflowListenerDispatcher listenerDispatcher,
            ObjectMapper objectMapper
    ) {
        for (NodeExecutor executor : executors) {
            executorMap.put(executor.supportedType(), executor);
        }
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.listenerDispatcher = listenerDispatcher;
        this.objectMapper = objectMapper;
    }

    /**
     * 解析流程定义 JSON 为内存 DAG 图对象。
     *
     * @param graphJson 流程图 JSON 字符串
     * @return DAG 图对象
     */
    public WorkflowGraph parseGraph(String graphJson) {
        if (graphJson == null || graphJson.isBlank()) {
            return new WorkflowGraph(List.of(), List.of());
        }
        return objectMapper.readValue(graphJson, WorkflowGraph.class);
    }

    /**
     * 从起始节点启动流程实例推进。
     *
     * @param instance 流程实例
     * @param graph    流程 DAG 图
     */
    public void start(WfInstanceEntity instance, WorkflowGraph graph) {
        WorkflowGraph.WorkflowNode startNode = graph.findStartNode();
        if (startNode == null) {
            failInstance(instance, "流程定义缺少起始节点（START）");
            return;
        }
        Deque<String> queue = new ArrayDeque<>();
        queue.add(startNode.id());
        advance(instance, graph, queue);
    }

    /**
     * 在指定人工审批节点通过后，从其下游后继节点继续推进流程（支持多并行分支增量合并）。
     *
     * @param instance        流程实例
     * @param graph           流程 DAG 图
     * @param completedNodeId 刚刚完成的人工节点 ID
     */
    public void resumeAfterNode(WfInstanceEntity instance, WorkflowGraph graph, String completedNodeId) {
        Set<String> waitingNodes = readCurrentNodeIds(instance.getCurrentNodeIds());
        // 仅当该节点已无其他活动等待执行记录时，才从等待集合中移除，防止同节点遗留未办理待办时提前完结
        if (!hasActiveWaitingExecution(instance.getId(), completedNodeId)) {
            waitingNodes.remove(completedNodeId);
        }

        List<WorkflowGraph.WorkflowEdge> nextEdges = graph.findOutgoingEdges(completedNodeId, null);
        if (nextEdges.isEmpty()) {
            if (waitingNodes.isEmpty()) {
                completeOrFailIfUnjoined(instance, readVariables(instance.getVariables()));
            } else {
                saveWaitingState(instance, waitingNodes, readVariables(instance.getVariables()));
            }
            return;
        }
        Deque<String> queue = new ArrayDeque<>();
        for (WorkflowGraph.WorkflowEdge edge : nextEdges) {
            queue.add(edge.target());
        }
        advance(instance, graph, queue, waitingNodes);
    }

    /**
     * 退回至开始节点时，暂停在开始节点等待发起人修改表单并重新提交（不自动穿过开始节点）。
     *
     * @param instance  流程实例
     * @param startNode 开始节点定义
     * @return 新建的开始节点执行记录（状态为 WAITING）
     */
    public WfNodeExecutionEntity pauseAtStartNode(WfInstanceEntity instance, WorkflowGraph.WorkflowNode startNode) {
        OffsetDateTime now = OffsetDateTime.now();
        WfNodeExecutionEntity execution = new WfNodeExecutionEntity();
        execution.setId(UuidV7Util.nextId());
        execution.setTenantId(instance.getTenantId());
        execution.setInstanceId(instance.getId());
        execution.setNodeId(startNode.id());
        execution.setNodeName(startNode.label() != null && !startNode.label().isBlank() ? startNode.label() : "开始节点");
        execution.setNodeType(WorkflowNodeType.START.name());
        execution.setStatus(WorkflowNodeExecutionStatus.WAITING.name());
        execution.setInputData(instance.getVariables() != null ? instance.getVariables() : "{}");
        execution.setOutputData("{}");
        execution.setTokenUsage("{}");
        execution.setDurationMs(0L);
        execution.setStartedAt(now);
        nodeExecutionMapper.insert(execution);

        String currentNodesJson = writeJsonSafe(List.of(startNode.id()));
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setErrorMessage(null);
        instance.setFinishedAt(null);
        instance.setCurrentNodeIds(currentNodesJson);
        instance.setUpdatedAt(now);
        // 显式清空 error_message 与 finished_at（避免 MyBatis-Plus updateById 默认忽略 null 字段导致旧值残留）
        instanceMapper.update(
                new LambdaUpdateWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getId, instance.getId())
                        .set(WfInstanceEntity::getStatus, WorkflowInstanceStatus.WAITING_HUMAN.name())
                        .set(WfInstanceEntity::getErrorMessage, null)
                        .set(WfInstanceEntity::getFinishedAt, null)
                        .set(WfInstanceEntity::getCurrentNodeIds, currentNodesJson, JSONB_TYPE_HANDLER_MAPPING)
                        .set(WfInstanceEntity::getUpdatedAt, now)
        );
        return execution;
    }

    /**
     * 从指定目标节点重新推进流程（用于失败节点手动重试或人工退回至历史节点）。
     *
     * @param instance     流程实例
     * @param graph        流程 DAG 图
     * @param targetNodeId 目标节点 ID
     */
    public void jumpToNode(WfInstanceEntity instance, WorkflowGraph graph, String targetNodeId) {
        jumpToNodes(instance, graph, targetNodeId != null ? List.of(targetNodeId) : List.of());
    }

    /**
     * 从多个目标节点同时重新推进流程（用于失败重试时增量恢复失败节点与被连带取消的内/外层并行分支）。
     * <p>
     * 仅清理从 {@code targetNodeIds} 正向可达的下游 {@code PARALLEL(JOIN)} 变量，
     * 完整保留位于重试起点上游、已执行完成的 {@code JOIN} 节点输出变量。
     * </p>
     *
     * @param instance      流程实例
     * @param graph         流程 DAG 图
     * @param targetNodeIds 待重新推进的目标节点 ID 集合
     */
    public void jumpToNodes(WfInstanceEntity instance, WorkflowGraph graph, Collection<String> targetNodeIds) {
        Set<String> normalizedTargets = new LinkedHashSet<>();
        if (targetNodeIds != null) {
            for (String id : targetNodeIds) {
                if (id != null && !id.isBlank()) {
                    normalizedTargets.add(id.trim());
                }
            }
        }
        clearDownstreamJoinVariables(instance, graph, normalizedTargets);
        OffsetDateTime now = OffsetDateTime.now();
        instance.setStatus(WorkflowInstanceStatus.RUNNING.name());
        instance.setErrorMessage(null);
        instance.setFinishedAt(null);
        instance.setCurrentNodeIds("[]");
        instance.setUpdatedAt(now);
        // 显式清空 error_message 与 finished_at（避免 MyBatis-Plus updateById 忽略 null 列导致失败实例重试后仍残留结束时间与失败原因）
        LambdaUpdateWrapper<WfInstanceEntity> resetWrapper = new LambdaUpdateWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getId, instance.getId())
                .set(WfInstanceEntity::getStatus, WorkflowInstanceStatus.RUNNING.name())
                .set(WfInstanceEntity::getErrorMessage, null)
                .set(WfInstanceEntity::getFinishedAt, null)
                .set(WfInstanceEntity::getCurrentNodeIds, "[]", JSONB_TYPE_HANDLER_MAPPING)
                .set(WfInstanceEntity::getUpdatedAt, now);
        if (instance.getVariables() != null) {
            resetWrapper.set(WfInstanceEntity::getVariables, instance.getVariables(), JSONB_TYPE_HANDLER_MAPPING);
        }
        instanceMapper.update(resetWrapper);

        Deque<String> queue = new ArrayDeque<>(normalizedTargets);
        advance(instance, graph, queue, new LinkedHashSet<>());
    }

    /**
     * 仅清理从本次跳转起点集合正向可达（含自身）且尚未在本轮完成的 PARALLEL(JOIN) 节点变量：
     * <ul>
     *   <li>上游已完成 JOIN 的变量天然不在 {@code downstreamNodes} 中，予以保留；</li>
     *   <li>对于虽在下游但本轮已 COMPLETED 且本次跳转不会重跑其共同上游 FORK 的 JOIN（如 JOIN(ANY) 已完成后迟到分支重试），
     *       因到达时会返回 ALREADY_JOINED 跳过执行，同样保留其已有汇聚输出变量，避免下游读取缺失。</li>
     * </ul>
     *
     * @param instance     流程实例
     * @param graph        流程 DAG 图
     * @param startNodeIds 本次跳转起点节点 ID 集合
     */
    private void clearDownstreamJoinVariables(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            Set<String> startNodeIds
    ) {
        if (instance == null || graph == null || graph.nodes() == null || graph.nodes().isEmpty()
                || startNodeIds == null || startNodeIds.isEmpty()) {
            return;
        }
        Map<String, Object> variables = readVariables(instance.getVariables());
        if (variables.isEmpty()) {
            return;
        }
        Set<String> downstreamNodes = collectDownstreamNodeIds(graph, startNodeIds);
        List<WfNodeExecutionEntity> cachedExecutions = null;
        boolean removed = false;
        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node == null || !downstreamNodes.contains(node.id())
                    || !isParallelJoinNode(node, parseNodeTypeOrNull(node.type()))
                    || !variables.containsKey(node.id())) {
                continue;
            }
            Set<String> upstreamForkIds = findCommonUpstreamForkNodeIds(graph, node.id());
            boolean willReenterFork = false;
            for (String forkId : upstreamForkIds) {
                if (downstreamNodes.contains(forkId)) {
                    willReenterFork = true;
                    break;
                }
            }
            if (!willReenterFork && instance.getId() != null) {
                if (cachedExecutions == null) {
                    cachedExecutions = nodeExecutionMapper.selectList(
                            new LambdaQueryWrapper<WfNodeExecutionEntity>()
                                    .eq(WfNodeExecutionEntity::getInstanceId, instance.getId())
                                    .orderByDesc(WfNodeExecutionEntity::getStartedAt)
                                    .orderByDesc(WfNodeExecutionEntity::getId)
                    );
                    if (cachedExecutions == null) {
                        cachedExecutions = List.of();
                    }
                }
                if (isJoinCompletedInCurrentRound(cachedExecutions, upstreamForkIds, node.id())) {
                    continue;
                }
            }
            if (variables.remove(node.id()) != null) {
                removed = true;
            }
        }
        if (removed) {
            instance.setVariables(writeJsonSafe(variables));
        }
    }

    /**
     * 与 {@code ParallelNodeExecutor} 保持一致的水位线语义：仅以共同上游 FORK 完成记录和 RETURNED 记录作为本轮重置点，
     * 判断指定 JOIN 节点在本轮是否已完成（不含迟到分支的 FAILED 记录）。
     *
     * @param executions      流程实例按时间倒序排列的节点执行记录列表
     * @param upstreamForkIds 共同上游并行分叉（FORK）节点 ID 集合
     * @param joinNodeId      并行汇聚（JOIN）节点 ID
     * @return 指定 JOIN 节点在本轮已完成返回 true，否则返回 false
     */
    private boolean isJoinCompletedInCurrentRound(
            List<WfNodeExecutionEntity> executions,
            Set<String> upstreamForkIds,
            String joinNodeId
    ) {
        if (executions == null || executions.isEmpty()) {
            return false;
        }
        WfNodeExecutionEntity latestJoinCompleted = null;
        for (WfNodeExecutionEntity exec : executions) {
            if (exec != null && joinNodeId.equals(exec.getNodeId())
                    && WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(exec.getStatus())) {
                latestJoinCompleted = exec;
                break;
            }
        }
        if (latestJoinCompleted == null) {
            return false;
        }
        WfNodeExecutionEntity latestResetAnchor = null;
        for (WfNodeExecutionEntity exec : executions) {
            if (exec == null) {
                continue;
            }
            boolean isReset = WorkflowNodeExecutionStatus.RETURNED.name().equalsIgnoreCase(exec.getStatus())
                    || (upstreamForkIds.contains(exec.getNodeId())
                    && WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(exec.getStatus()));
            if (isReset) {
                latestResetAnchor = exec;
                break;
            }
        }
        return latestResetAnchor == null || compareExecutionOrder(latestJoinCompleted, latestResetAnchor) > 0;
    }

    /**
     * 从起点集合正向广度优先遍历流程图，收集所有可达下游节点 ID（含起点本身）。
     *
     * @param graph        流程图模型
     * @param startNodeIds 起始节点 ID 集合
     * @return 正向可达节点 ID 集合
     */
    private Set<String> collectDownstreamNodeIds(WorkflowGraph graph, Set<String> startNodeIds) {
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        for (String startId : startNodeIds) {
            if (startId != null && visited.add(startId)) {
                queue.add(startId);
            }
        }
        while (!queue.isEmpty()) {
            String curr = queue.poll();
            for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(curr, null)) {
                if (edge.target() != null && visited.add(edge.target())) {
                    queue.add(edge.target());
                }
            }
        }
        return visited;
    }

    /**
     * 宽松解析节点类型枚举，为空或无法识别时返回 null。
     *
     * @param raw 原始节点类型文本
     * @return 节点类型枚举或 null
     */
    private WorkflowNodeType parseNodeTypeOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return WorkflowNodeType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 按当前图规模动态计算单次推进的最大安全步数上限：
     * <ul>
     *     <li>小图/环路图保持 {@link #MAX_EXECUTION_STEPS}（50）步熔断；</li>
     *     <li>无环长流程按 {@code nodes + edges + 16} 自动放宽并受 {@link #MAX_EXECUTION_STEPS_HARD_CAP} 保护，
     *     避免超过 50 个节点的合法无环流程被误判死循环。</li>
     * </ul>
     *
     * @param graph 流程 DAG 图
     * @return 单次推进允许的最大执行步数
     */
    private int resolveMaxExecutionSteps(WorkflowGraph graph) {
        if (graph == null) {
            return MAX_EXECUTION_STEPS;
        }
        int nodeCount = graph.nodes() != null ? graph.nodes().size() : 0;
        int edgeCount = graph.edges() != null ? graph.edges().size() : 0;
        int dynamicLimit = Math.max(MAX_EXECUTION_STEPS, nodeCount + edgeCount + 16);
        return Math.min(MAX_EXECUTION_STEPS_HARD_CAP, dynamicLimit);
    }

    /**
     * 从空等待节点集合开始推进流程执行队列。
     *
     * @param instance 流程实例
     * @param graph    流程 DAG 图
     * @param queue    待执行节点 ID 队列
     */
    private void advance(WfInstanceEntity instance, WorkflowGraph graph, Deque<String> queue) {
        advance(instance, graph, queue, new LinkedHashSet<>());
    }

    /**
     * 按拓扑顺序循环推进待执行节点队列，处理自动推进、人工挂起、受控动作挂起、并行汇聚及异常收敛。
     *
     * @param instance     流程实例
     * @param graph        流程 DAG 图
     * @param queue        待执行节点 ID 队列
     * @param waitingNodes 当前处于等待态的节点 ID 集合
     */
    private void advance(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            Deque<String> queue,
            Set<String> waitingNodes
    ) {
        Map<String, Object> variables = readVariables(instance.getVariables());
        int maxSteps = resolveMaxExecutionSteps(graph);
        int steps = 0;

        while (!queue.isEmpty()) {
            if (++steps > maxSteps) {
                failInstance(instance, "流程执行步数超过上限（" + maxSteps + "），请检查连线是否存在死循环", variables);
                return;
            }
            String nodeId = queue.poll();
            WorkflowGraph.WorkflowNode node = graph.findNode(nodeId);
            if (node == null) {
                failInstance(instance, "未找到节点定义: " + nodeId, variables);
                return;
            }

            WorkflowNodeType nodeType = parseNodeType(node.type());
            NodeExecutor executor = executorMap.get(nodeType);
            if (executor == null) {
                failInstance(instance, "暂不支持的节点类型: " + node.type(), variables);
                return;
            }

            // 并行多条路径汇入同一审批节点时：
            // 1) 若该节点已存在活动等待执行（WAITING / WAITING_ACTION），严禁重复派单；
            // 2) 若该共享审批节点（多入边）在本轮已 COMPLETED 过（A 分支先审批完、B 分支后到达），跳过重复派单
            if (nodeType == WorkflowNodeType.APPROVAL) {
                if (waitingNodes.contains(node.id()) || hasActiveWaitingExecution(instance.getId(), node.id())) {
                    waitingNodes.add(node.id());
                    continue;
                }
                if (graph.findIncomingEdges(node.id()).size() > 1
                        && hasCompletedInCurrentRound(instance, graph, node.id())) {
                    continue;
                }
            }

            // 存量在途并行多分支直连同一 END 节点兜底（仅针对多入边 END，避免误伤 JOIN(ANY) -> END 单入边放行）：
            // 仅检查当前 END 自身上游祖先中是否仍有在队列或等待中的活动节点，避免被通往其他 END 的无关分支误跳过；
            // 同时叠加本轮已完成去重，确保同一 END 在本轮精确执行一次。
            if (nodeType == WorkflowNodeType.END && graph.findIncomingEdges(node.id()).size() > 1) {
                Set<String> endAncestors = graph.findAncestorNodeIds(node.id());
                boolean hasPendingUpstream = queue.stream().anyMatch(endAncestors::contains)
                        || waitingNodes.stream().anyMatch(endAncestors::contains);
                if (hasPendingUpstream || hasCompletedInCurrentRound(instance, graph, node.id())) {
                    continue;
                }
            }

            OffsetDateTime nodeStart = OffsetDateTime.now();
            boolean isJoinNode = isParallelJoinNode(node, nodeType);
            WfNodeExecutionEntity existingJoin = isJoinNode
                    ? findActiveWaitingJoinExecution(instance.getId(), node.id())
                    : null;
            boolean reusedExecution = existingJoin != null;

            WfNodeExecutionEntity execution;
            if (reusedExecution) {
                execution = existingJoin;
            } else {
                execution = new WfNodeExecutionEntity();
                execution.setId(UuidV7Util.nextId());
                execution.setTenantId(instance.getTenantId());
                execution.setInstanceId(instance.getId());
                execution.setNodeId(node.id());
                execution.setNodeName(node.label() != null ? node.label() : node.id());
                execution.setNodeType(nodeType.name());
                execution.setStatus(WorkflowNodeExecutionStatus.RUNNING.name());
                execution.setInputData(writeJsonSafe(variables));
                execution.setOutputData("{}");
                execution.setTokenUsage("{}");
                execution.setDurationMs(0L);
                execution.setStartedAt(nodeStart);
                if (!isJoinNode) {
                    nodeExecutionMapper.insert(execution);
                }
            }

            try {
                // 触发节点进入前业务监听（支持同步阻断与变量回写）
                if (!reusedExecution) {
                    listenerDispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                            instance, node, WorkflowListenerEventType.NODE_ENTER, null,
                            instance.getStarterId(), instance.getStarterName(), "", variables,
                            execution.getId() != null ? execution.getId().toString() : null));
                }

                NodeExecutionContext ctx = new NodeExecutionContext(instance, graph, node, execution, variables);
                NodeExecutionResult result = executor.execute(ctx);
                OffsetDateTime now = OffsetDateTime.now();
                OffsetDateTime effectiveStart = execution.getStartedAt() != null ? execution.getStartedAt() : nodeStart;
                long durationMs = Math.max(0L, now.toInstant().toEpochMilli() - effectiveStart.toInstant().toEpochMilli());

                Map<String, Object> output = result.output() != null ? result.output() : Map.of();

                // JOIN(ANY) 迟到分支静默忽略，既不覆盖已完成的汇聚输出变量，也不产生多余的 WAITING_JOIN 轨迹记录
                if (isJoinNode && !reusedExecution
                        && result.action() == NodeExecutionResult.Action.WAIT_JOIN
                        && JOIN_STATUS_ALREADY_JOINED.equals(String.valueOf(output.get("status")))) {
                    continue;
                }

                if (!output.isEmpty() && nodeType != WorkflowNodeType.START) {
                    variables.put(node.id(), output);
                }

                execution.setOutputData(writeJsonSafe(output));
                execution.setTokenUsage(writeJsonSafe(result.tokenUsage()));

                if (result.action() == NodeExecutionResult.Action.FAILED) {
                    String errMsg = String.valueOf(output.getOrDefault("error", "节点执行失败"));
                    execution.setStatus(WorkflowNodeExecutionStatus.FAILED.name());
                    execution.setDurationMs(durationMs);
                    execution.setErrorMessage(errMsg);
                    execution.setFinishedAt(now);
                    attachPendingQueueToFailureOutput(execution, queue);
                    persistExecutionState(execution, isJoinNode && !reusedExecution);
                    failInstance(instance, "节点[" + execution.getNodeName() + "]执行失败: " + errMsg, variables);
                    return;
                } else if (result.action() == NodeExecutionResult.Action.WAIT_HUMAN) {
                    // 人工节点尚未完成，不写入引擎派单毫秒耗时，待审批完成时统一计算真实停留时长
                    execution.setStatus(WorkflowNodeExecutionStatus.WAITING.name());
                    execution.setDurationMs(0L);
                    execution.setFinishedAt(null);
                    persistExecutionState(execution, false);
                    waitingNodes.add(node.id());
                } else if (result.action() == NodeExecutionResult.Action.WAIT_ACTION) {
                    // 受控外部动作已提交待确认/回写，挂起等待动作完成与回写后再推进下游（Wave 1 G2）
                    execution.setStatus(WorkflowNodeExecutionStatus.WAITING_ACTION.name());
                    execution.setDurationMs(0L);
                    execution.setFinishedAt(null);
                    persistExecutionState(execution, false);
                    waitingNodes.add(node.id());
                } else if (result.action() == NodeExecutionResult.Action.WAIT_JOIN) {
                    execution.setStatus(WorkflowNodeExecutionStatus.WAITING_JOIN.name());
                    execution.setDurationMs(reusedExecution ? durationMs : 0L);
                    execution.setFinishedAt(null);
                    persistExecutionState(execution, isJoinNode && !reusedExecution);
                } else if (result.action() == NodeExecutionResult.Action.COMPLETE_WORKFLOW) {
                    execution.setStatus(WorkflowNodeExecutionStatus.COMPLETED.name());
                    execution.setDurationMs(durationMs);
                    execution.setFinishedAt(now);
                    persistExecutionState(execution, isJoinNode && !reusedExecution);
                    listenerDispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                            instance, node, WorkflowListenerEventType.NODE_COMPLETE, null,
                            instance.getStarterId(), instance.getStarterName(), "", variables,
                            execution.getId() != null ? execution.getId().toString() : null));
                    if (queue.isEmpty() && waitingNodes.isEmpty()) {
                        completeOrFailIfUnjoined(instance, variables);
                        return;
                    }
                // 默认分支：按节点输出路由句柄查找下游出边并入队推进
                } else {
                    List<WorkflowGraph.WorkflowEdge> nextEdges =
                            graph.findOutgoingEdges(node.id(), result.branchHandle());
                    if (nextEdges.isEmpty() && nodeType == WorkflowNodeType.CONDITION) {
                        String branchHint = result.branchHandle() != null && !result.branchHandle().isBlank()
                                ? result.branchHandle()
                                : "默认分支";
                        String errMsg = "条件节点[" + execution.getNodeName() + "]命中的分支[" + branchHint + "]未连接下游节点";
                        execution.setStatus(WorkflowNodeExecutionStatus.FAILED.name());
                        execution.setDurationMs(durationMs);
                        execution.setErrorMessage(errMsg);
                        execution.setFinishedAt(now);
                        attachPendingQueueToFailureOutput(execution, queue);
                        persistExecutionState(execution, isJoinNode && !reusedExecution);
                        failInstance(instance, errMsg, variables);
                        return;
                    }
                    execution.setStatus(WorkflowNodeExecutionStatus.COMPLETED.name());
                    execution.setDurationMs(durationMs);
                    execution.setFinishedAt(now);
                    persistExecutionState(execution, isJoinNode && !reusedExecution);
                    listenerDispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                            instance, node, WorkflowListenerEventType.NODE_COMPLETE, null,
                            instance.getStarterId(), instance.getStarterName(), "", variables,
                            execution.getId() != null ? execution.getId().toString() : null));
                    if (nextEdges.isEmpty()) {
                        if (queue.isEmpty() && waitingNodes.isEmpty()) {
                            completeOrFailIfUnjoined(instance, variables);
                            return;
                        }
                    }
                    for (WorkflowGraph.WorkflowEdge edge : nextEdges) {
                        queue.add(edge.target());
                    }
                }
            } catch (BusinessException ex) {
                throw ex;
            } catch (Exception ex) {
                log.warn("工作流节点执行异常: instanceId={}, nodeId={}, error={}",
                        instance.getId(), node.id(), ex.getMessage(), ex);
                OffsetDateTime now = OffsetDateTime.now();
                OffsetDateTime effectiveStart = execution.getStartedAt() != null ? execution.getStartedAt() : nodeStart;
                long durationMs = Math.max(0L, now.toInstant().toEpochMilli() - effectiveStart.toInstant().toEpochMilli());
                execution.setStatus(WorkflowNodeExecutionStatus.FAILED.name());
                execution.setDurationMs(durationMs);
                execution.setErrorMessage(ex.getMessage());
                execution.setFinishedAt(now);
                attachPendingQueueToFailureOutput(execution, queue);
                persistExecutionState(execution, isJoinNode && !reusedExecution);
                failInstance(instance, "节点[" + execution.getNodeName() + "]执行失败: " + ex.getMessage(), variables);
                return;
            }
        }

        if (!waitingNodes.isEmpty()) {
            saveWaitingState(instance, waitingNodes, variables);
        } else {
            completeOrFailIfUnjoined(instance, variables);
        }
    }

    /**
     * 判断给定节点是否为并行汇聚（JOIN）网关。
     *
     * @param node     流程图节点
     * @param nodeType 解析后的节点类型
     * @return 为 PARALLEL 且模式为 JOIN 返回 true
     */
    private boolean isParallelJoinNode(WorkflowGraph.WorkflowNode node, WorkflowNodeType nodeType) {
        if (nodeType != WorkflowNodeType.PARALLEL || node == null) {
            return false;
        }
        return ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.JOIN;
    }

    /**
     * 查找指定并行汇聚节点当前活跃的 WAITING_JOIN 执行记录，用于多分支到达时复用同一轨迹。
     *
     * @param instanceId 流程实例 ID
     * @param nodeId     汇聚节点 ID
     * @return 活跃的 WAITING_JOIN 执行记录，不存在则返回 null
     */
    private WfNodeExecutionEntity findActiveWaitingJoinExecution(UUID instanceId, String nodeId) {
        Page<WfNodeExecutionEntity> page = nodeExecutionMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getNodeId, nodeId)
                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_JOIN.name())
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        );
        if (page == null || page.getRecords() == null || page.getRecords().isEmpty()) {
            return null;
        }
        return page.getRecords().getFirst();
    }

    /**
     * 将失败瞬间尚未出队的所有节点（含兄弟分支与已入队的 JOIN 节点）记录到失败节点的 {@code output_data} 中，
     * 避免并行分支或已入队的汇聚节点在失败返回时丢失。
     *
     * @param execution 当前失败的节点执行记录
     * @param queue     失败瞬间内存队列中尚未出队的节点 ID 队列
     */
    private void attachPendingQueueToFailureOutput(
            WfNodeExecutionEntity execution,
            Deque<String> queue
    ) {
        if (execution == null || queue == null || queue.isEmpty()) {
            return;
        }
        Set<String> pendingNodeIds = new LinkedHashSet<>();
        for (String queuedId : queue) {
            if (queuedId == null || queuedId.isBlank() || queuedId.equals(execution.getNodeId())) {
                continue;
            }
            pendingNodeIds.add(queuedId);
        }
        if (pendingNodeIds.isEmpty()) {
            return;
        }
        Map<String, Object> output = readVariables(execution.getOutputData());
        output.put(OUTPUT_KEY_PENDING_QUEUE_NODES, List.copyOf(pendingNodeIds));
        execution.setOutputData(writeJsonSafe(output));
    }

    /**
     * 持久化节点执行记录状态（按需新增或局部更新关键状态、输出与耗时字段）。
     *
     * @param execution    节点执行记录实体
     * @param shouldInsert 为 true 时执行插入，否则执行定向更新
     */
    private void persistExecutionState(WfNodeExecutionEntity execution, boolean shouldInsert) {
        if (shouldInsert) {
            nodeExecutionMapper.insert(execution);
            return;
        }
        nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getId, execution.getId())
                        .set(WfNodeExecutionEntity::getStatus, execution.getStatus())
                        .set(WfNodeExecutionEntity::getOutputData, execution.getOutputData(), JSONB_TYPE_HANDLER_MAPPING)
                        .set(WfNodeExecutionEntity::getTokenUsage, execution.getTokenUsage(), JSONB_TYPE_HANDLER_MAPPING)
                        .set(WfNodeExecutionEntity::getDurationMs, execution.getDurationMs())
                        .set(WfNodeExecutionEntity::getErrorMessage, execution.getErrorMessage())
                        .set(WfNodeExecutionEntity::getFinishedAt, execution.getFinishedAt())
        );
    }

    /**
     * 受控动作确认生效并完成本地回写后（或确认失败收敛后），按动作绑定节点幂等续跑流程（Wave 1 G2）。
     *
     * @param instance       已加行锁的流程实例
     * @param graph          实例启动时绑定的流程版本 DAG 图
     * @param nodeExecutionId 挂起等待的节点执行记录 ID
     * @param actionResult   动作收敛结果（含是否成功、消息与回执输出）
     */
    public void resumeFromControlledAction(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            UUID nodeExecutionId,
            ControlledActionResumeResult actionResult
    ) {
        if (instance == null || graph == null || nodeExecutionId == null || actionResult == null) {
            return;
        }
        String currentStatus = instance.getStatus();
        if (WorkflowInstanceStatus.COMPLETED.name().equals(currentStatus)
                || WorkflowInstanceStatus.FAILED.name().equals(currentStatus)
                || WorkflowInstanceStatus.REJECTED.name().equals(currentStatus)
                || WorkflowInstanceStatus.CANCELLED.name().equals(currentStatus)) {
            return;
        }
        WfNodeExecutionEntity nodeExec = nodeExecutionMapper.selectById(nodeExecutionId);
        if (nodeExec == null || !WorkflowNodeExecutionStatus.WAITING_ACTION.name().equals(nodeExec.getStatus())) {
            // 幂等与驳回/取消保护：仅允许处于 WAITING_ACTION 的挂起节点被受控动作回写续跑，
            // 若节点已被驳回/失败/终止取消（CANCELLED/RETURNED/EXPIRED）或已完成/失败，直接跳过绝不推进旧分支
            return;
        }

        OffsetDateTime now = OffsetDateTime.now();
        long durationMs = nodeExec.getStartedAt() != null
                ? Math.max(0L, now.toInstant().toEpochMilli() - nodeExec.getStartedAt().toInstant().toEpochMilli())
                : 0L;
        Set<String> remainingWaiting = readCurrentNodeIds(instance.getCurrentNodeIds());
        if (!remainingWaiting.remove(nodeExec.getNodeId())) {
            // 实例当前活跃挂起节点已不再包含该动作节点（例如已退回发起人重提），拒绝推进旧分支
            return;
        }
        Map<String, Object> variables = readVariables(instance.getVariables());

        if (!actionResult.succeeded()) {
            String errMsg = actionResult.message() != null && !actionResult.message().isBlank()
                    ? actionResult.message()
                    : "受控外部动作执行或回写失败";
            nodeExec.setStatus(WorkflowNodeExecutionStatus.FAILED.name());
            nodeExec.setErrorMessage(errMsg);
            nodeExec.setDurationMs(durationMs);
            nodeExec.setFinishedAt(now);
            persistExecutionState(nodeExec, false);
            failInstance(instance, "受控动作节点[" + nodeExec.getNodeName() + "]收敛失败: " + errMsg);
            return;
        }

        Map<String, Object> output = actionResult.output() != null ? actionResult.output() : Map.of();
        if (!output.isEmpty()) {
            variables.put(nodeExec.getNodeId(), output);
        }
        nodeExec.setStatus(WorkflowNodeExecutionStatus.COMPLETED.name());
        nodeExec.setOutputData(writeJsonSafe(output));
        nodeExec.setDurationMs(durationMs);
        nodeExec.setFinishedAt(now);
        persistExecutionState(nodeExec, false);

        // 受控动作确认生效且本地回写完成后，审批节点才真正完结，此时派发 NODE_COMPLETE 监听器
        WorkflowGraph.WorkflowNode completedNode = graph.findNode(nodeExec.getNodeId());
        dispatchNodeCompleteListener(instance, completedNode, nodeExec.getId(), variables);

        List<WorkflowGraph.WorkflowEdge> nextEdges = graph.findOutgoingEdges(nodeExec.getNodeId(), null);
        if (nextEdges.isEmpty()) {
            if (remainingWaiting.isEmpty()) {
                completeOrFailIfUnjoined(instance, variables);
            } else {
                saveWaitingState(instance, remainingWaiting, variables);
            }
            return;
        }

        instance.setVariables(writeJsonSafe(variables));
        List<String> nextNodeIds = nextEdges.stream().map(WorkflowGraph.WorkflowEdge::target).toList();
        advance(instance, graph, new ArrayDeque<>(nextNodeIds), remainingWaiting);
    }

    /**
     * 派发指定节点执行记录对应的 {@code NODE_COMPLETE} 监听器（携带 {@code nodeExecutionId} 确定性幂等作用域），
     * 供正常续跑及并行重试恢复已回写受控动作节点复用，确保不漏发且回滚重试不重复触发。
     *
     * @param instance        流程实例
     * @param node            已完成的节点定义
     * @param nodeExecutionId 节点执行记录 ID
     * @param variables       当前流程变量上下文（同步监听器回写变量会直接合并到此 Map）
     */
    public void dispatchNodeCompleteListener(
            WfInstanceEntity instance,
            WorkflowGraph.WorkflowNode node,
            UUID nodeExecutionId,
            Map<String, Object> variables
    ) {
        if (instance == null || node == null) {
            return;
        }
        listenerDispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                instance, node, WorkflowListenerEventType.NODE_COMPLETE, null,
                instance.getStarterId(), instance.getStarterName(), "", variables,
                nodeExecutionId != null ? nodeExecutionId.toString() : null));
    }

    /**
     * 在受控动作本地回写恢复成功后，重新调度因先前失败收敛而被取消的未完成并行兄弟分支节点，
     * 避免并行汇聚节点（JOIN ALL）因兄弟分支待办已取消而再次死锁失败。
     *
     * @param instance       已加行锁的流程实例
     * @param graph          实例启动时绑定的流程版本 DAG 图
     * @param siblingNodeIds 待重新调度的未完成并行兄弟节点 ID 列表
     */
    public void resumeCancelledSiblingNodes(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            List<String> siblingNodeIds
    ) {
        if (instance == null || graph == null || siblingNodeIds == null || siblingNodeIds.isEmpty()) {
            return;
        }
        String currentStatus = instance.getStatus();
        if (WorkflowInstanceStatus.COMPLETED.name().equals(currentStatus)
                || WorkflowInstanceStatus.REJECTED.name().equals(currentStatus)
                || WorkflowInstanceStatus.CANCELLED.name().equals(currentStatus)) {
            return;
        }
        Set<String> waitingNodes = readCurrentNodeIds(instance.getCurrentNodeIds());
        Deque<String> queue = new ArrayDeque<>();
        for (String nodeId : siblingNodeIds) {
            if (nodeId != null && !nodeId.isBlank() && !waitingNodes.contains(nodeId)) {
                queue.add(nodeId);
            }
        }
        if (queue.isEmpty()) {
            return;
        }
        instance.setStatus(WorkflowInstanceStatus.RUNNING.name());
        instance.setErrorMessage(null);
        instance.setFinishedAt(null);
        instanceMapper.updateById(instance);
        advance(instance, graph, queue, waitingNodes);
    }

    /**
     * 受控动作回写续跑载荷。
     *
     * @param succeeded 是否确认生效且本地回写成功
     * @param message   状态或失败说明
     * @param output    写入节点输出与流程变量的回执数据
     */
    public record ControlledActionResumeResult(
            boolean succeeded,
            String message,
            Map<String, Object> output
    ) {
    }

    /**
     * 刷新绑定受控动作的审批节点挂起态（审批通过后节点由 {@code WAITING} 转为 {@code WAITING_ACTION}，
     * 据此更新流程实例为 {@code WAITING_ACTION}，若存在并行人工审批则保留 {@code WAITING_HUMAN}）。
     *
     * @param instance 已加行锁的流程实例
     */
    public void refreshWaitingStateForControlledAction(WfInstanceEntity instance) {
        if (instance == null) {
            return;
        }
        Set<String> waitingNodes = readCurrentNodeIds(instance.getCurrentNodeIds());
        Map<String, Object> variables = readVariables(instance.getVariables());
        saveWaitingState(instance, waitingNodes, variables);
    }

    /**
     * 保存流程实例挂起等待状态、当前活跃等待节点集合与最新上下文变量。
     *
     * @param instance     流程实例
     * @param waitingNodes 活跃等待节点 ID 集合
     * @param variables    流程上下文变量
     */
    private void saveWaitingState(WfInstanceEntity instance, Set<String> waitingNodes, Map<String, Object> variables) {
        WorkflowInstanceStatus resolvedStatus = resolveWaitingInstanceStatus(instance.getId(), waitingNodes);
        instance.setStatus(resolvedStatus.name());
        instance.setCurrentNodeIds(writeJsonSafe(waitingNodes));
        instance.setVariables(writeJsonSafe(variables));
        instanceMapper.updateById(instance);
    }

    /**
     * 根据剩余活跃挂起节点精确推导实例等待状态：
     * 并行场景下若仍有人工审批节点处于 WAITING，保留 WAITING_HUMAN（同时在 currentNodeIds 中保留 WAITING_ACTION 节点）；
     * 若仅剩受控动作等待节点，则标记为 WAITING_ACTION，避免把动作等待错误覆写为 WAITING_HUMAN。
     *
     * @param instanceId   流程实例 ID
     * @param waitingNodes 当前活跃挂起节点 ID 集合
     * @return 推导后的流程实例等待状态枚举
     */
    private WorkflowInstanceStatus resolveWaitingInstanceStatus(UUID instanceId, Set<String> waitingNodes) {
        if (instanceId == null || waitingNodes == null || waitingNodes.isEmpty()) {
            return WorkflowInstanceStatus.WAITING_HUMAN;
        }
        List<WfNodeExecutionEntity> activeWaiting = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .in(WfNodeExecutionEntity::getNodeId, waitingNodes)
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.WAITING.name(),
                                WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
        );
        if (activeWaiting == null || activeWaiting.isEmpty()) {
            return WorkflowInstanceStatus.WAITING_HUMAN;
        }
        boolean hasHumanWaiting = activeWaiting.stream()
                .anyMatch(e -> WorkflowNodeExecutionStatus.WAITING.name().equals(e.getStatus()));
        boolean hasActionWaiting = activeWaiting.stream()
                .anyMatch(e -> WorkflowNodeExecutionStatus.WAITING_ACTION.name().equals(e.getStatus()));
        if (!hasHumanWaiting && hasActionWaiting) {
            return WorkflowInstanceStatus.WAITING_ACTION;
        }
        return WorkflowInstanceStatus.WAITING_HUMAN;
    }

    /**
     * 解析流程实例 {@code current_node_ids} JSON 数组为有序节点 ID 集合。
     *
     * @param json 当前节点 ID 列表 JSON
     * @return 有序节点 ID 集合
     */
    private Set<String> readCurrentNodeIds(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashSet<>();
        }
        try {
            List<String> list = objectMapper.readValue(json, new TypeReference<List<String>>() {});
            return list != null ? new LinkedHashSet<>(list) : new LinkedHashSet<>();
        } catch (Exception ex) {
            log.warn("解析工作流当前等待节点列表 JSON 失败: {}", ex.getMessage());
            return new LinkedHashSet<>();
        }
    }

    /**
     * 完结前校验是否存在未收敛的并行汇聚节点（WAITING_JOIN）：
     * 若无任何剩余活跃待办/队列可再触发汇聚，则属于并行汇聚死锁/漏汇，必须将未收敛的汇聚节点标记为 FAILED
     * （确保失败重试入口可定位失败节点）并将实例收敛为 FAILED，而非错误 COMPLETED。
     *
     * @param instance  流程实例
     * @param variables 流程上下文变量
     */
    private void completeOrFailIfUnjoined(WfInstanceEntity instance, Map<String, Object> variables) {
        if (hasActiveWaitingJoinExecution(instance.getId())) {
            String errMsg = "流程存在未收敛的并行汇聚节点（WAITING_JOIN），无法正常完结";
            OffsetDateTime now = OffsetDateTime.now();
            nodeExecutionMapper.update(
                    new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                            .eq(WfNodeExecutionEntity::getInstanceId, instance.getId())
                            .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_JOIN.name())
                            .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.FAILED.name())
                            .set(WfNodeExecutionEntity::getErrorMessage, errMsg)
                            .set(WfNodeExecutionEntity::getFinishedAt, now)
            );
            failInstance(instance, errMsg, variables);
            return;
        }
        completeInstance(instance, variables);
    }

    /**
     * 判断共享审批节点在当前执行轮次中是否已经完成过：
     * 取该节点最新 COMPLETED 记录，与本轮重置水位线（最新 RETURNED / FAILED / 上游共同 FORK 完成记录）比较，
     * 仅当 COMPLETED 严格晚于所有重置水位线时视为本轮已完成，避免驳回重跑或失败重试被误跳过。
     *
     * @param instance 流程实例
     * @param graph    流程 DAG 图
     * @param nodeId   目标节点 ID
     * @return 当前轮次已完成返回 true，否则返回 false
     */
    private boolean hasCompletedInCurrentRound(WfInstanceEntity instance, WorkflowGraph graph, String nodeId) {
        if (instance == null || instance.getId() == null || nodeId == null || nodeId.isBlank()) {
            return false;
        }
        List<WfNodeExecutionEntity> executions = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instance.getId())
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
                        .orderByDesc(WfNodeExecutionEntity::getId)
        );
        if (executions == null || executions.isEmpty()) {
            return false;
        }
        WfNodeExecutionEntity latestCompleted = null;
        for (WfNodeExecutionEntity exec : executions) {
            if (exec != null && nodeId.equals(exec.getNodeId())
                    && WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(exec.getStatus())) {
                latestCompleted = exec;
                break;
            }
        }
        if (latestCompleted == null) {
            return false;
        }
        Set<String> upstreamForkIds = findCommonUpstreamForkNodeIds(graph, nodeId);
        WfNodeExecutionEntity latestResetAnchor = null;
        for (WfNodeExecutionEntity exec : executions) {
            if (exec == null) {
                continue;
            }
            boolean isReset = WorkflowNodeExecutionStatus.RETURNED.name().equalsIgnoreCase(exec.getStatus())
                    || WorkflowNodeExecutionStatus.FAILED.name().equalsIgnoreCase(exec.getStatus())
                    || (upstreamForkIds.contains(exec.getNodeId())
                    && WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(exec.getStatus()));
            if (isReset) {
                latestResetAnchor = exec;
                break;
            }
        }
        return latestResetAnchor == null || compareExecutionOrder(latestCompleted, latestResetAnchor) > 0;
    }

    /**
     * 计算共享审批节点所有入边分支的共同上游 FORK 集合（各入边上游 FORK 集合的交集），
     * 防止嵌套并行中某条子分支的内层 FORK 被误当作整轮重置水位线。
     *
     * @param graph  流程 DAG 图
     * @param nodeId 目标节点 ID
     * @return 共同上游并行分叉（FORK）节点 ID 集合
     */
    private Set<String> findCommonUpstreamForkNodeIds(WorkflowGraph graph, String nodeId) {
        if (graph == null || nodeId == null) {
            return Set.of();
        }
        List<WorkflowGraph.WorkflowEdge> incomingEdges = graph.findIncomingEdges(nodeId);
        if (incomingEdges.isEmpty()) {
            return Set.of();
        }
        Set<String> commonForks = null;
        for (WorkflowGraph.WorkflowEdge edge : incomingEdges) {
            if (edge == null || edge.source() == null || edge.source().isBlank()) {
                continue;
            }
            Set<String> branchForks = findUpstreamForksForSource(graph, edge.source());
            if (commonForks == null) {
                commonForks = new LinkedHashSet<>(branchForks);
            } else {
                commonForks.retainAll(branchForks);
            }
            if (commonForks.isEmpty()) {
                return Set.of();
            }
        }
        return commonForks != null ? commonForks : Set.of();
    }

    /**
     * 反向广度优先遍历流程图，收集指定源节点的所有上游并行分叉（FORK）节点 ID。
     *
     * @param graph         流程图模型
     * @param startSourceId 反向遍历起始节点 ID
     * @return 上游 FORK 节点 ID 集合
     */
    private Set<String> findUpstreamForksForSource(WorkflowGraph graph, String startSourceId) {
        Set<String> forkNodeIds = new LinkedHashSet<>();
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(startSourceId);
        visited.add(startSourceId);
        if (isParallelForkNode(graph.findNode(startSourceId))) {
            forkNodeIds.add(startSourceId);
        }
        while (!queue.isEmpty()) {
            String currentId = queue.poll();
            for (WorkflowGraph.WorkflowEdge edge : graph.findIncomingEdges(currentId)) {
                String sourceId = edge.source();
                if (sourceId == null || !visited.add(sourceId)) {
                    continue;
                }
                if (isParallelForkNode(graph.findNode(sourceId))) {
                    forkNodeIds.add(sourceId);
                }
                queue.add(sourceId);
            }
        }
        return forkNodeIds;
    }

    /**
     * 判断给定节点是否为并行分叉（FORK）网关。
     *
     * @param node 流程图节点
     * @return 为 PARALLEL 且模式为 FORK 返回 true
     */
    private boolean isParallelForkNode(WorkflowGraph.WorkflowNode node) {
        if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
            return false;
        }
        return ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.FORK;
    }

    /**
     * 比较两条节点执行记录的先后顺序（优先比较 startedAt，相同时按 UUIDv7 主键比较）。
     *
     * @param left  左执行记录
     * @param right 右执行记录
     * @return 比较结果（负数/零/正数）
     */
    private int compareExecutionOrder(WfNodeExecutionEntity left, WfNodeExecutionEntity right) {
        if (left.getStartedAt() != null && right.getStartedAt() != null) {
            int cmp = left.getStartedAt().compareTo(right.getStartedAt());
            if (cmp != 0) {
                return cmp;
            }
        }
        if (left.getId() != null && right.getId() != null) {
            return left.getId().compareTo(right.getId());
        }
        return 0;
    }

    /**
     * 检查指定节点是否仍存在活跃的人工或受控动作等待执行记录（WAITING / WAITING_ACTION）。
     *
     * @param instanceId 流程实例 ID
     * @param nodeId     节点 ID
     * @return 存在活跃等待记录返回 true
     */
    private boolean hasActiveWaitingExecution(UUID instanceId, String nodeId) {
        if (instanceId == null || nodeId == null || nodeId.isBlank()) {
            return false;
        }
        Long count = nodeExecutionMapper.selectCount(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getNodeId, nodeId)
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.WAITING.name(),
                                WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
        );
        return count != null && count > 0;
    }

    /**
     * 检查流程实例是否仍存在尚未收敛的并行汇聚节点（WAITING_JOIN）。
     *
     * @param instanceId 流程实例 ID
     * @return 存在未收敛汇聚节点返回 true
     */
    private boolean hasActiveWaitingJoinExecution(UUID instanceId) {
        if (instanceId == null) {
            return false;
        }
        Long count = nodeExecutionMapper.selectCount(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_JOIN.name())
        );
        return count != null && count > 0;
    }

    /**
     * 将流程实例标记为已完成（COMPLETED），清空等待节点列表并持久化最终变量与完成时间。
     *
     * @param instance  流程实例
     * @param variables 最终上下文变量
     */
    private void completeInstance(WfInstanceEntity instance, Map<String, Object> variables) {
        OffsetDateTime now = OffsetDateTime.now();
        instance.setStatus(WorkflowInstanceStatus.COMPLETED.name());
        instance.setCurrentNodeIds("[]");
        instance.setVariables(writeJsonSafe(variables));
        instance.setFinishedAt(now);
        instanceMapper.updateById(instance);
    }

    /**
     * 将流程实例收敛为失败态（不覆盖原有变量快照）。
     *
     * @param instance     流程实例
     * @param errorMessage 失败原因说明
     */
    private void failInstance(WfInstanceEntity instance, String errorMessage) {
        failInstance(instance, errorMessage, null);
    }

    /**
     * 将流程实例收敛为失败态，并同步取消同实例下未完成的并行待办、活跃节点及未执行受控动作。
     *
     * @param instance     流程实例
     * @param errorMessage 失败原因说明
     * @param variables    最新上下文变量（非 null 时一并持久化以支持失败重试）
     */
    private void failInstance(WfInstanceEntity instance, String errorMessage, Map<String, Object> variables) {
        OffsetDateTime now = OffsetDateTime.now();
        // 同步收敛同实例下并行分支遗留的待办、未完结节点与尚未执行的受控外部动作，防止孤儿待办滞留或超时覆写实例状态
        if (taskMapper != null && instance.getId() != null) {
            taskMapper.update(
                    new LambdaUpdateWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getInstanceId, instance.getId())
                            .in(WfTaskEntity::getStatus, List.of(
                                    WorkflowTaskStatus.PENDING.name(),
                                    WorkflowTaskStatus.WAITING_TURN.name()))
                            .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                            .set(WfTaskEntity::getHandledAt, now)
            );
        }
        if (instance.getId() != null) {
            nodeExecutionMapper.update(
                    new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                            .eq(WfNodeExecutionEntity::getInstanceId, instance.getId())
                            .in(WfNodeExecutionEntity::getStatus, List.of(
                                    WorkflowNodeExecutionStatus.RUNNING.name(),
                                    WorkflowNodeExecutionStatus.WAITING.name(),
                                    WorkflowNodeExecutionStatus.WAITING_JOIN.name(),
                                    WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
                            .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.CANCELLED.name())
                            .set(WfNodeExecutionEntity::getFinishedAt, now)
            );
        }
        if (controlledActionMapper != null && instance.getId() != null) {
            controlledActionMapper.update(
                    new LambdaUpdateWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getInstanceId, instance.getId())
                            .in(WfControlledActionEntity::getStatus, List.of(
                                    ControlledActionStatus.PENDING_APPROVAL.name(),
                                    ControlledActionStatus.APPROVED.name()))
                            .set(WfControlledActionEntity::getStatus, ControlledActionStatus.CANCELLED.name())
                            .set(WfControlledActionEntity::getExternalMessage,
                                    "流程执行失败，自动取消尚未执行的受控外部动作")
                            .set(WfControlledActionEntity::getUpdatedAt, now)
            );
        }
        instance.setStatus(WorkflowInstanceStatus.FAILED.name());
        instance.setCurrentNodeIds("[]");
        // 保留本轮已成功执行的同轮上游节点输出，确保下游故障恢复后重试仍可读取上游数据
        if (variables != null) {
            instance.setVariables(writeJsonSafe(variables));
        }
        instance.setErrorMessage(errorMessage);
        instance.setFinishedAt(now);
        instanceMapper.updateById(instance);
    }

    /**
     * 严格解析节点类型枚举，未知类型时抛出非法参数异常。
     *
     * @param raw 原始节点类型文本
     * @return 节点类型枚举
     */
    private WorkflowNodeType parseNodeType(String raw) {
        try {
            return WorkflowNodeType.valueOf(raw.trim().toUpperCase());
        } catch (Exception ex) {
            throw new IllegalArgumentException("未知的节点类型: " + raw);
        }
    }

    /**
     * 将流程上下文变量 JSON 字符串反序列化为有序可变 Map，失败时记告警并返回空 Map。
     *
     * @param json 变量 JSON 文本
     * @return 变量 Map
     */
    private Map<String, Object> readVariables(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("解析工作流实例上下文变量 JSON 失败: {}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 安全序列化对象为 JSON 字符串，失败时记告警并回退为空对象字符串。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("序列化工作流 JSON 载荷失败: {}", ex.getMessage());
            return "{}";
        }
    }
}
