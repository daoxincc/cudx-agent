package com.cudx.cloud.workflow.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.support.ExactNumberMapDeserializer;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 工作流图拓扑与本轮执行水位线分析协作者。
 * <p>
 * 负责并行分叉/汇聚（FORK/JOIN）拓扑分析、下游 JOIN 变量按轮次清理、
 * 共享节点本轮完成判定、最大步数防环计算以及工作流上下文 JSON 读写。
 */
@Slf4j
final class WorkflowGraphRoundTopologySupport {

    private static final int MAX_EXECUTION_STEPS = 50;
    private static final int MAX_EXECUTION_STEPS_HARD_CAP = 2000;

    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造工作流图拓扑与轮次分析协作者。
     *
     * @param nodeExecutionMapper 节点执行记录 Mapper
     * @param objectMapper        JSON 序列化器
     */
    WorkflowGraphRoundTopologySupport(
            WfNodeExecutionMapper nodeExecutionMapper,
            ObjectMapper objectMapper
    ) {
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.objectMapper = objectMapper;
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
    void clearDownstreamJoinVariables(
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
     * 判断共享审批节点在当前执行轮次中是否已经完成过：
     * 取该节点最新 COMPLETED 记录，与本轮重置水位线（最新 RETURNED / FAILED / 上游共同 FORK 完成记录）比较，
     * 仅当 COMPLETED 严格晚于所有重置水位线时视为本轮已完成，避免驳回重跑或失败重试被误跳过。
     *
     * @param instance 流程实例
     * @param graph    流程 DAG 图
     * @param nodeId   目标节点 ID
     * @return 当前轮次已完成返回 true，否则返回 false
     */
    boolean hasCompletedInCurrentRound(WfInstanceEntity instance, WorkflowGraph graph, String nodeId) {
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
     * 判断给定节点是否为并行汇聚（JOIN）网关。
     *
     * @param node     流程图节点
     * @param nodeType 解析后的节点类型
     * @return 为 PARALLEL 且模式为 JOIN 返回 true
     */
    boolean isParallelJoinNode(WorkflowGraph.WorkflowNode node, WorkflowNodeType nodeType) {
        if (nodeType != WorkflowNodeType.PARALLEL || node == null) {
            return false;
        }
        return ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.JOIN;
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
     * 严格解析节点类型枚举，未知类型时抛出非法参数异常。
     *
     * @param raw 原始节点类型文本
     * @return 节点类型枚举
     */
    WorkflowNodeType parseNodeType(String raw) {
        try {
            return WorkflowNodeType.valueOf(raw.trim().toUpperCase());
        } catch (Exception ex) {
            throw new IllegalArgumentException("未知的节点类型: " + raw);
        }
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
    int resolveMaxExecutionSteps(WorkflowGraph graph) {
        if (graph == null) {
            return MAX_EXECUTION_STEPS;
        }
        int nodeCount = graph.nodes() != null ? graph.nodes().size() : 0;
        int edgeCount = graph.edges() != null ? graph.edges().size() : 0;
        int dynamicLimit = Math.max(MAX_EXECUTION_STEPS, nodeCount + edgeCount + 16);
        return Math.min(MAX_EXECUTION_STEPS_HARD_CAP, dynamicLimit);
    }

    /**
     * 将流程上下文变量 JSON 字符串反序列化为有序可变 Map（保留高精度十进制数值），失败时记告警并返回空 Map。
     *
     * @param json 变量 JSON 文本
     * @return 变量 Map
     */
    Map<String, Object> readVariables(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return ExactNumberMapDeserializer.readExactMap(objectMapper, json);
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
    String writeJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("序列化工作流 JSON 载荷失败: {}", ex.getMessage());
            return "{}";
        }
    }

    /**
     * 解析流程实例 {@code current_node_ids} JSON 数组为有序节点 ID 集合。
     *
     * @param json 当前节点 ID 列表 JSON
     * @return 有序节点 ID 集合
     */
    Set<String> readCurrentNodeIds(String json) {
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
}
