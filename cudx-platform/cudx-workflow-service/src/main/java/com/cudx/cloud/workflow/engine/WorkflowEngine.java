package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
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

    /** 失败节点输出中记录“失败瞬间内存队列中尚未出队的节点 ID 列表”的受保护键名，供增量重试完整恢复前沿。 */
    public static final String OUTPUT_KEY_PENDING_QUEUE_NODES =
            WorkflowEngineStatePersistenceSupport.OUTPUT_KEY_PENDING_QUEUE_NODES;

    private static final String JOIN_STATUS_ALREADY_JOINED = "ALREADY_JOINED";

    private final Map<WorkflowNodeType, NodeExecutor> executorMap = new EnumMap<>(WorkflowNodeType.class);
    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WorkflowListenerDispatcher listenerDispatcher;
    private final ObjectMapper objectMapper;
    private final WorkflowGraphRoundTopologySupport topologySupport;
    private final WorkflowEngineStatePersistenceSupport statePersistenceSupport;
    private WfTaskMapper taskMapper;
    private WfControlledActionMapper controlledActionMapper;

    /**
     * 可选注入审批任务 Mapper，用于实例失败收敛时清理并行分支残留待办。
     *
     * @param taskMapper 审批任务 Mapper
     */
    @Autowired(required = false)
    public void setTaskMapper(WfTaskMapper taskMapper) {
        this.taskMapper = taskMapper;
    }

    /**
     * 可选注入受控动作 Mapper，用于实例失败收敛时取消尚未执行的外部动作。
     *
     * @param controlledActionMapper 受控动作 Mapper
     */
    @Autowired(required = false)
    public void setControlledActionMapper(WfControlledActionMapper controlledActionMapper) {
        this.controlledActionMapper = controlledActionMapper;
    }

    /**
     * 构造工作流核心推进引擎并注册各类型节点执行器与内部协作者。
     *
     * @param executors           节点执行器列表
     * @param instanceMapper      流程实例 Mapper
     * @param nodeExecutionMapper 节点执行记录 Mapper
     * @param listenerDispatcher  工作流监听器派发器
     * @param objectMapper        JSON 序列化器
     */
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
        this.topologySupport = new WorkflowGraphRoundTopologySupport(nodeExecutionMapper, objectMapper);
        this.statePersistenceSupport = new WorkflowEngineStatePersistenceSupport(
                instanceMapper,
                nodeExecutionMapper,
                this.topologySupport,
                new WorkflowEngineStatePersistenceSupport.OptionalMapperSuppliers(
                        () -> this.taskMapper,
                        () -> this.controlledActionMapper
                )
        );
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
            statePersistenceSupport.failInstance(instance, "流程定义缺少起始节点（START）");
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
        Set<String> waitingNodes = topologySupport.readCurrentNodeIds(instance.getCurrentNodeIds());
        // 仅当该节点已无其他活动等待执行记录时，才从等待集合中移除，防止同节点遗留未办理待办时提前完结
        if (!statePersistenceSupport.hasActiveWaitingExecution(instance.getId(), completedNodeId)) {
            waitingNodes.remove(completedNodeId);
        }

        List<WorkflowGraph.WorkflowEdge> nextEdges = graph.findOutgoingEdges(completedNodeId, null);
        if (nextEdges.isEmpty()) {
            if (waitingNodes.isEmpty()) {
                statePersistenceSupport.completeOrFailIfUnjoined(
                        instance, topologySupport.readVariables(instance.getVariables()));
            } else {
                statePersistenceSupport.saveWaitingState(
                        instance, waitingNodes, topologySupport.readVariables(instance.getVariables()));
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
        return statePersistenceSupport.createPausedStartExecution(instance, startNode);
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
        topologySupport.clearDownstreamJoinVariables(instance, graph, normalizedTargets);
        statePersistenceSupport.resetInstanceForJump(instance);

        Deque<String> queue = new ArrayDeque<>(normalizedTargets);
        advance(instance, graph, queue, new LinkedHashSet<>());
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
        Map<String, Object> variables = topologySupport.readVariables(instance.getVariables());
        int maxSteps = topologySupport.resolveMaxExecutionSteps(graph);
        int steps = 0;

        while (!queue.isEmpty()) {
            if (++steps > maxSteps) {
                statePersistenceSupport.failInstance(
                        instance, "流程执行步数超过上限（" + maxSteps + "），请检查连线是否存在死循环", variables);
                return;
            }
            String nodeId = queue.poll();
            WorkflowGraph.WorkflowNode node = graph.findNode(nodeId);
            if (node == null) {
                statePersistenceSupport.failInstance(instance, "未找到节点定义: " + nodeId, variables);
                return;
            }

            WorkflowNodeType nodeType = topologySupport.parseNodeType(node.type());
            NodeExecutor executor = executorMap.get(nodeType);
            if (executor == null) {
                statePersistenceSupport.failInstance(instance, "暂不支持的节点类型: " + node.type(), variables);
                return;
            }

            // 并行多条路径汇入同一审批节点时：
            // 1) 若该节点已存在活动等待执行（WAITING / WAITING_ACTION），严禁重复派单；
            // 2) 若该共享审批节点（多入边）在本轮已 COMPLETED 过（A 分支先审批完、B 分支后到达），跳过重复派单
            if (nodeType == WorkflowNodeType.APPROVAL) {
                if (waitingNodes.contains(node.id())
                        || statePersistenceSupport.hasActiveWaitingExecution(instance.getId(), node.id())) {
                    waitingNodes.add(node.id());
                    continue;
                }
                if (graph.findIncomingEdges(node.id()).size() > 1
                        && topologySupport.hasCompletedInCurrentRound(instance, graph, node.id())) {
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
                if (hasPendingUpstream || topologySupport.hasCompletedInCurrentRound(instance, graph, node.id())) {
                    continue;
                }
            }

            OffsetDateTime nodeStart = OffsetDateTime.now();
            boolean isJoinNode = topologySupport.isParallelJoinNode(node, nodeType);
            WfNodeExecutionEntity existingJoin = isJoinNode
                    ? statePersistenceSupport.findActiveWaitingJoinExecution(instance.getId(), node.id())
                    : null;
            boolean reusedExecution = existingJoin != null;

            WfNodeExecutionEntity execution = reusedExecution
                    ? existingJoin
                    : statePersistenceSupport.createRunningExecution(instance, node, nodeType, variables);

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

                execution.setOutputData(topologySupport.writeJsonSafe(output));
                execution.setTokenUsage(topologySupport.writeJsonSafe(result.tokenUsage()));

                if (result.action() == NodeExecutionResult.Action.FAILED) {
                    String errMsg = String.valueOf(output.getOrDefault("error", "节点执行失败"));
                    execution.setStatus(WorkflowNodeExecutionStatus.FAILED.name());
                    execution.setDurationMs(durationMs);
                    execution.setErrorMessage(errMsg);
                    execution.setFinishedAt(now);
                    statePersistenceSupport.attachPendingQueueToFailureOutput(execution, queue);
                    statePersistenceSupport.persistExecutionState(execution, isJoinNode && !reusedExecution);
                    statePersistenceSupport.failInstance(
                            instance, "节点[" + execution.getNodeName() + "]执行失败: " + errMsg, variables);
                    return;
                } else if (result.action() == NodeExecutionResult.Action.WAIT_HUMAN) {
                    // 人工节点尚未完成，不写入引擎派单毫秒耗时，待审批完成时统一计算真实停留时长
                    execution.setStatus(WorkflowNodeExecutionStatus.WAITING.name());
                    execution.setDurationMs(0L);
                    execution.setFinishedAt(null);
                    statePersistenceSupport.persistExecutionState(execution, false);
                    waitingNodes.add(node.id());
                } else if (result.action() == NodeExecutionResult.Action.WAIT_ACTION) {
                    // 受控外部动作已提交待确认/回写，挂起等待动作完成与回写后再推进下游（Wave 1 G2）
                    execution.setStatus(WorkflowNodeExecutionStatus.WAITING_ACTION.name());
                    execution.setDurationMs(0L);
                    execution.setFinishedAt(null);
                    statePersistenceSupport.persistExecutionState(execution, false);
                    waitingNodes.add(node.id());
                } else if (result.action() == NodeExecutionResult.Action.WAIT_JOIN) {
                    execution.setStatus(WorkflowNodeExecutionStatus.WAITING_JOIN.name());
                    execution.setDurationMs(reusedExecution ? durationMs : 0L);
                    execution.setFinishedAt(null);
                    statePersistenceSupport.persistExecutionState(execution, isJoinNode && !reusedExecution);
                } else if (result.action() == NodeExecutionResult.Action.COMPLETE_WORKFLOW) {
                    execution.setStatus(WorkflowNodeExecutionStatus.COMPLETED.name());
                    execution.setDurationMs(durationMs);
                    execution.setFinishedAt(now);
                    statePersistenceSupport.persistExecutionState(execution, isJoinNode && !reusedExecution);
                    listenerDispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                            instance, node, WorkflowListenerEventType.NODE_COMPLETE, null,
                            instance.getStarterId(), instance.getStarterName(), "", variables,
                            execution.getId() != null ? execution.getId().toString() : null));
                    if (queue.isEmpty() && waitingNodes.isEmpty()) {
                        statePersistenceSupport.completeOrFailIfUnjoined(instance, variables);
                        return;
                    }
                // 默认分支：按节点输出路由句柄查找下游出边并入队推进
                } else {
                    if (nodeType == WorkflowNodeType.CONDITION
                            && (result.branchHandle() == null || result.branchHandle().isBlank())) {
                        String errMsg = "条件节点[" + execution.getNodeName() + "]未返回有效的分支标识，已停止推进以防错误分流";
                        execution.setStatus(WorkflowNodeExecutionStatus.FAILED.name());
                        execution.setDurationMs(durationMs);
                        execution.setErrorMessage(errMsg);
                        execution.setFinishedAt(now);
                        statePersistenceSupport.attachPendingQueueToFailureOutput(execution, queue);
                        statePersistenceSupport.persistExecutionState(execution, isJoinNode && !reusedExecution);
                        statePersistenceSupport.failInstance(instance, errMsg, variables);
                        return;
                    }
                    String effectiveHandle = nodeType == WorkflowNodeType.CONDITION
                            ? result.branchHandle().trim()
                            : result.branchHandle();
                    List<WorkflowGraph.WorkflowEdge> nextEdges =
                            graph.findOutgoingEdges(node.id(), effectiveHandle);
                    if (nextEdges.isEmpty() && nodeType == WorkflowNodeType.CONDITION) {
                        String branchHint = effectiveHandle;
                        String errMsg = "条件节点[" + execution.getNodeName() + "]命中的分支[" + branchHint + "]未连接下游节点";
                        execution.setStatus(WorkflowNodeExecutionStatus.FAILED.name());
                        execution.setDurationMs(durationMs);
                        execution.setErrorMessage(errMsg);
                        execution.setFinishedAt(now);
                        statePersistenceSupport.attachPendingQueueToFailureOutput(execution, queue);
                        statePersistenceSupport.persistExecutionState(execution, isJoinNode && !reusedExecution);
                        statePersistenceSupport.failInstance(instance, errMsg, variables);
                        return;
                    }
                    execution.setStatus(WorkflowNodeExecutionStatus.COMPLETED.name());
                    execution.setDurationMs(durationMs);
                    execution.setFinishedAt(now);
                    statePersistenceSupport.persistExecutionState(execution, isJoinNode && !reusedExecution);
                    listenerDispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                            instance, node, WorkflowListenerEventType.NODE_COMPLETE, null,
                            instance.getStarterId(), instance.getStarterName(), "", variables,
                            execution.getId() != null ? execution.getId().toString() : null));
                    if (nextEdges.isEmpty()) {
                        if (queue.isEmpty() && waitingNodes.isEmpty()) {
                            statePersistenceSupport.completeOrFailIfUnjoined(instance, variables);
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
                statePersistenceSupport.attachPendingQueueToFailureOutput(execution, queue);
                statePersistenceSupport.persistExecutionState(execution, isJoinNode && !reusedExecution);
                statePersistenceSupport.failInstance(
                        instance, "节点[" + execution.getNodeName() + "]执行失败: " + ex.getMessage(), variables);
                return;
            }
        }

        if (!waitingNodes.isEmpty()) {
            statePersistenceSupport.saveWaitingState(instance, waitingNodes, variables);
        } else {
            statePersistenceSupport.completeOrFailIfUnjoined(instance, variables);
        }
    }

    /**
     * 受控动作确认生效并完成本地回写后（或确认失败收敛后），按动作绑定节点幂等续跑流程（Wave 1 G2）。
     *
     * @param instance        已加行锁的流程实例
     * @param graph           实例启动时绑定的流程版本 DAG 图
     * @param nodeExecutionId 挂起等待的节点执行记录 ID
     * @param actionResult    动作收敛结果（含是否成功、消息与回执输出）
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
        Set<String> remainingWaiting = topologySupport.readCurrentNodeIds(instance.getCurrentNodeIds());
        if (!remainingWaiting.remove(nodeExec.getNodeId())) {
            // 实例当前活跃挂起节点已不再包含该动作节点（例如已退回发起人重提），拒绝推进旧分支
            return;
        }
        Map<String, Object> variables = topologySupport.readVariables(instance.getVariables());

        if (!actionResult.succeeded()) {
            String errMsg = actionResult.message() != null && !actionResult.message().isBlank()
                    ? actionResult.message()
                    : "受控外部动作执行或回写失败";
            nodeExec.setStatus(WorkflowNodeExecutionStatus.FAILED.name());
            nodeExec.setErrorMessage(errMsg);
            nodeExec.setDurationMs(durationMs);
            nodeExec.setFinishedAt(now);
            statePersistenceSupport.persistExecutionState(nodeExec, false);
            statePersistenceSupport.failInstance(instance, "受控动作节点[" + nodeExec.getNodeName() + "]收敛失败: " + errMsg);
            return;
        }

        Map<String, Object> output = actionResult.output() != null ? actionResult.output() : Map.of();
        if (!output.isEmpty()) {
            variables.put(nodeExec.getNodeId(), output);
        }
        nodeExec.setStatus(WorkflowNodeExecutionStatus.COMPLETED.name());
        nodeExec.setOutputData(topologySupport.writeJsonSafe(output));
        nodeExec.setDurationMs(durationMs);
        nodeExec.setFinishedAt(now);
        statePersistenceSupport.persistExecutionState(nodeExec, false);

        // 受控动作确认生效且本地回写完成后，审批节点才真正完结，此时派发 NODE_COMPLETE 监听器
        WorkflowGraph.WorkflowNode completedNode = graph.findNode(nodeExec.getNodeId());
        dispatchNodeCompleteListener(instance, completedNode, nodeExec.getId(), variables);

        List<WorkflowGraph.WorkflowEdge> nextEdges = graph.findOutgoingEdges(nodeExec.getNodeId(), null);
        if (nextEdges.isEmpty()) {
            if (remainingWaiting.isEmpty()) {
                statePersistenceSupport.completeOrFailIfUnjoined(instance, variables);
            } else {
                statePersistenceSupport.saveWaitingState(instance, remainingWaiting, variables);
            }
            return;
        }

        instance.setVariables(topologySupport.writeJsonSafe(variables));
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
        Set<String> waitingNodes = topologySupport.readCurrentNodeIds(instance.getCurrentNodeIds());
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
        Set<String> waitingNodes = topologySupport.readCurrentNodeIds(instance.getCurrentNodeIds());
        Map<String, Object> variables = topologySupport.readVariables(instance.getVariables());
        statePersistenceSupport.saveWaitingState(instance, waitingNodes, variables);
    }
}
