package com.cudx.cloud.workflow.engine.executor;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.enums.ParallelJoinStrategy;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 并行分叉与汇聚网关执行器（PARALLEL）。
 * <ul>
 *     <li>{@code mode = FORK}：并行分叉网关，向所有下游出边广播推进；</li>
 *     <li>{@code mode = JOIN}：并行汇聚网关，支持 {@code ALL}（全部入边分支到达后推进）与 {@code ANY}（任一到达即推进），
 *     并按当前执行轮次（最新上游 FORK / 驳回回退水位线 + 各分支最新执行态）隔离历史轮次，避免驳回重跑时跨轮串数或误判已汇聚。</li>
 * </ul>
 */
@Component
public class ParallelNodeExecutor implements NodeExecutor {

    private static final String JOIN_STATUS_ALREADY_JOINED = "ALREADY_JOINED";

    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final ObjectMapper objectMapper;

    @Autowired
    public ParallelNodeExecutor(WfNodeExecutionMapper nodeExecutionMapper, ObjectMapper objectMapper) {
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    public ParallelNodeExecutor(WfNodeExecutionMapper nodeExecutionMapper) {
        this(nodeExecutionMapper, new ObjectMapper());
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.PARALLEL;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        ParallelGatewayMode mode = ParallelGatewayMode.parseOrDefault(config.get("mode"));
        if (mode != ParallelGatewayMode.JOIN) {
            List<WorkflowGraph.WorkflowEdge> outgoing = context.graph().findOutgoingEdges(context.node().id(), null);
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("mode", ParallelGatewayMode.FORK.name());
            output.put("branchCount", outgoing.size());
            return NodeExecutionResult.continueWith(output);
        }

        UUID instanceId = context.instance().getId();
        String joinNodeId = context.node().id();
        ParallelJoinStrategy joinStrategy = ParallelJoinStrategy.parseOrDefault(config.get("joinStrategy"));
        List<WorkflowGraph.WorkflowEdge> incomingEdges = context.graph().findIncomingEdges(joinNodeId);
        Set<String> requiredSources = incomingEdges.stream()
                .map(WorkflowGraph.WorkflowEdge::source)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        // 仅选取支配该 JOIN 所有入边分支的共同上游 FORK 作为本轮水位线，避免嵌套并行中的内层 FORK 误排除已完成的兄弟外层分支
        Set<String> upstreamForkNodeIds = findCommonUpstreamForkNodeIds(context.graph(), requiredSources);
        List<WfNodeExecutionEntity> instanceExecutions = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
                        .orderByDesc(WfNodeExecutionEntity::getId)
        );

        // 根据最新共同上游 FORK 与最新退回记录取较晚者作为当前轮次的重置水位线
        WfNodeExecutionEntity latestFork = findLatestCompletedExecution(instanceExecutions, upstreamForkNodeIds);
        WfNodeExecutionEntity latestReturn = findLatestReturnedExecution(instanceExecutions);
        WfNodeExecutionEntity latestResetAnchor = pickLaterExecution(latestFork, latestReturn);

        // JOIN 模式：仅当“本轮”（最新回退/重分叉之后）已完成过该汇聚节点时，才静默忽略后续迟到分支
        WfNodeExecutionEntity latestJoinCompleted = findLatestCompletedExecution(instanceExecutions, Set.of(joinNodeId));
        if (latestJoinCompleted != null
                && (latestResetAnchor == null || isStrictlyAfter(latestJoinCompleted, latestResetAnchor))) {
            return NodeExecutionResult.waitJoin(Map.of(
                    "mode", ParallelGatewayMode.JOIN.name(),
                    "status", JOIN_STATUS_ALREADY_JOINED));
        }

        if (joinStrategy == ParallelJoinStrategy.ANY || requiredSources.size() <= 1) {
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("mode", ParallelGatewayMode.JOIN.name());
            output.put("joinStrategy", joinStrategy.name());
            output.put("arrivedBranches", 1);
            output.put("requiredBranches", requiredSources.size());
            return NodeExecutionResult.continueWith(output);
        }

        // 按每条入边源节点的“最新非取消执行记录” + “不早于最新上游 FORK”双条件统计本轮已到达分支
        Map<String, WfNodeExecutionEntity> latestBySource = new LinkedHashMap<>();
        for (WfNodeExecutionEntity exec : instanceExecutions) {
            if (exec == null || !requiredSources.contains(exec.getNodeId())) {
                continue;
            }
            if (WorkflowNodeExecutionStatus.CANCELLED.name().equalsIgnoreCase(exec.getStatus())) {
                continue;
            }
            latestBySource.putIfAbsent(exec.getNodeId(), exec);
        }

        // 按入边源节点分组：同一条件节点可能存在多条互斥出口连向同一 JOIN，
        // 只要该源节点本轮完成且至少有一条指向当前 JOIN 的出口被命中，即视为该上游逻辑分支已到达
        Map<String, List<WorkflowGraph.WorkflowEdge>> edgesBySource = new LinkedHashMap<>();
        for (WorkflowGraph.WorkflowEdge edge : incomingEdges) {
            if (edge != null && edge.source() != null && !edge.source().isBlank()) {
                edgesBySource.computeIfAbsent(edge.source(), k -> new ArrayList<>()).add(edge);
            }
        }

        int arrivedBranches = 0;
        for (Map.Entry<String, List<WorkflowGraph.WorkflowEdge>> entry : edgesBySource.entrySet()) {
            WfNodeExecutionEntity latestSrc = latestBySource.get(entry.getKey());
            if (latestSrc == null
                    || !WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(latestSrc.getStatus())) {
                continue;
            }
            if (latestFork != null && !isNotBefore(latestSrc, latestFork)) {
                continue;
            }
            boolean matchedAnyIncomingEdge = false;
            for (WorkflowGraph.WorkflowEdge edge : entry.getValue()) {
                if (isIncomingEdgeTraversed(context.graph(), edge, latestSrc)) {
                    matchedAnyIncomingEdge = true;
                    break;
                }
            }
            if (matchedAnyIncomingEdge) {
                arrivedBranches++;
            }
        }

        int requiredBranches = edgesBySource.size();
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("mode", ParallelGatewayMode.JOIN.name());
        output.put("joinStrategy", ParallelJoinStrategy.ALL.name());
        output.put("arrivedBranches", arrivedBranches);
        output.put("requiredBranches", requiredBranches);

        if (arrivedBranches < requiredBranches) {
            return NodeExecutionResult.waitJoin(output);
        }
        return NodeExecutionResult.continueWith(output);
    }

    /**
     * 校验汇聚入边是否在本轮实际被命中走过（与 {@link WorkflowGraph#findOutgoingEdges(String, String)} 严格同构）。
     * <p>
     * 若入边源节点为条件分支（CONDITION）：
     * <ul>
     *   <li>当源节点未产出有效 {@code matchedBranchId}（如空配置条件节点沿全量出边透传）时，所有出边均视为实际走过；</li>
     *   <li>当源节点产出了非空 {@code matchedBranchId} 时，仅 {@code sourceHandle} 与之完全一致的入边才视为走过，
     *       无句柄入边或其他句柄入边一律返回 {@code false}。</li>
     * </ul>
     *
     * @param graph           流程 DAG 图
     * @param edge            待校验的汇聚入边
     * @param sourceExecution 入边源节点的本轮最新执行记录
     * @return 该入边在本轮实际被命中走过返回 true，否则返回 false
     */
    private boolean isIncomingEdgeTraversed(
            WorkflowGraph graph,
            WorkflowGraph.WorkflowEdge edge,
            WfNodeExecutionEntity sourceExecution
    ) {
        if (edge == null || edge.source() == null) {
            return false;
        }
        WorkflowGraph.WorkflowNode sourceNode = graph != null ? graph.findNode(edge.source()) : null;
        if (sourceNode == null || !WorkflowNodeType.CONDITION.name().equalsIgnoreCase(sourceNode.type())) {
            return true;
        }
        String matchedBranchId = extractMatchedBranchId(sourceExecution.getOutputData());
        if (matchedBranchId == null || matchedBranchId.isBlank()) {
            return true;
        }
        return matchedBranchId.equals(edge.sourceHandle());
    }

    /**
     * 从条件节点输出 JSON 中提取实际命中的分支句柄 ID。
     *
     * @param outputDataJson 节点输出 JSON 文本
     * @return 命中的分支句柄 ID，未配置或解析失败返回 null
     */
    private String extractMatchedBranchId(String outputDataJson) {
        if (outputDataJson == null || outputDataJson.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> outputMap = objectMapper.readValue(
                    outputDataJson, new TypeReference<Map<String, Object>>() {});
            Object matched = outputMap != null ? outputMap.get("matchedBranchId") : null;
            return matched != null ? String.valueOf(matched).trim() : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 计算所有入边源节点的共同上游 FORK 集合（各入边上游 FORK 集合的交集），
     * 防止嵌套并行中某条子分支的内层 FORK 污染外层 JOIN 的轮次水位线。
     *
     * @param graph           流程 DAG 图
     * @param requiredSources 汇聚节点所有入边的源节点 ID 集合
     * @return 共同上游并行分叉（FORK）节点 ID 集合
     */
    private Set<String> findCommonUpstreamForkNodeIds(WorkflowGraph graph, Set<String> requiredSources) {
        if (graph == null || requiredSources == null || requiredSources.isEmpty()) {
            return Set.of();
        }
        Set<String> commonForks = null;
        for (String sourceId : requiredSources) {
            if (sourceId == null || sourceId.isBlank()) {
                continue;
            }
            Set<String> branchForks = findUpstreamForksForSource(graph, sourceId);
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
        WorkflowGraph.WorkflowNode startNode = graph.findNode(startSourceId);
        if (isParallelForkNode(startNode)) {
            forkNodeIds.add(startSourceId);
        }
        while (!queue.isEmpty()) {
            String currentId = queue.poll();
            for (WorkflowGraph.WorkflowEdge edge : graph.findIncomingEdges(currentId)) {
                String sourceId = edge.source();
                if (sourceId == null || !visited.add(sourceId)) {
                    continue;
                }
                WorkflowGraph.WorkflowNode sourceNode = graph.findNode(sourceId);
                if (isParallelForkNode(sourceNode)) {
                    forkNodeIds.add(sourceId);
                }
                queue.add(sourceId);
            }
        }
        return forkNodeIds;
    }

    /**
     * 判断给定节点是否为并行分叉（FORK）网关节点。
     *
     * @param node 流程图节点
     * @return 若为 PARALLEL 且模式为 FORK 则返回 true
     */
    private boolean isParallelForkNode(WorkflowGraph.WorkflowNode node) {
        if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
            return false;
        }
        return ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.FORK;
    }

    /**
     * 在按时间倒序排列的执行记录中查找指定节点集合内最近一次已完成的执行记录。
     *
     * @param executions 流程实例执行记录列表（倒序）
     * @param nodeIds    目标节点 ID 集合
     * @return 最近一次已完成记录，未找到返回 null
     */
    private WfNodeExecutionEntity findLatestCompletedExecution(
            List<WfNodeExecutionEntity> executions,
            Set<String> nodeIds
    ) {
        if (executions == null || executions.isEmpty() || nodeIds == null || nodeIds.isEmpty()) {
            return null;
        }
        for (WfNodeExecutionEntity exec : executions) {
            if (exec != null && nodeIds.contains(exec.getNodeId())
                    && WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(exec.getStatus())) {
                return exec;
            }
        }
        return null;
    }

    /**
     * 在按时间倒序排列的执行记录中查找最近一次退回（RETURNED）记录。
     *
     * @param executions 流程实例执行记录列表（倒序）
     * @return 最近一次退回记录，未找到返回 null
     */
    private WfNodeExecutionEntity findLatestReturnedExecution(List<WfNodeExecutionEntity> executions) {
        if (executions == null || executions.isEmpty()) {
            return null;
        }
        for (WfNodeExecutionEntity exec : executions) {
            if (exec != null && WorkflowNodeExecutionStatus.RETURNED.name().equalsIgnoreCase(exec.getStatus())) {
                return exec;
            }
        }
        return null;
    }

    /**
     * 从两条执行记录中选取执行时序更晚的一条。
     *
     * @param first  第一条执行记录
     * @param second 第二条执行记录
     * @return 较晚的执行记录
     */
    private WfNodeExecutionEntity pickLaterExecution(WfNodeExecutionEntity first, WfNodeExecutionEntity second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return compareExecutionOrder(first, second) >= 0 ? first : second;
    }

    /**
     * 判断候选执行记录是否严格晚于锚点记录。
     *
     * @param candidate 候选记录
     * @param anchor    锚点记录
     * @return 严格晚于返回 true
     */
    private boolean isStrictlyAfter(WfNodeExecutionEntity candidate, WfNodeExecutionEntity anchor) {
        return compareExecutionOrder(candidate, anchor) > 0;
    }

    /**
     * 判断候选执行记录是否不早于锚点记录。
     *
     * @param candidate 候选记录
     * @param anchor    锚点记录
     * @return 大于等于锚点时序返回 true
     */
    private boolean isNotBefore(WfNodeExecutionEntity candidate, WfNodeExecutionEntity anchor) {
        return compareExecutionOrder(candidate, anchor) >= 0;
    }

    /**
     * 比较两条节点执行记录的先后顺序（优先比较 startedAt，相同时按时间有序 UUIDv7 主键比较）。
     *
     * @param left  左执行记录
     * @param right 右执行记录
     * @return 比较结果（负数/零/正数）
     */
    private int compareExecutionOrder(WfNodeExecutionEntity left, WfNodeExecutionEntity right) {
        if (left.getStartedAt() != null && right.getStartedAt() != null) {
            int timeCmp = left.getStartedAt().compareTo(right.getStartedAt());
            if (timeCmp != 0) {
                return timeCmp;
            }
        }
        if (left.getId() != null && right.getId() != null) {
            return left.getId().compareTo(right.getId());
        }
        return 0;
    }
}
