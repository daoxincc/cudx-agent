package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.RejectStrategy;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.model.ApprovalNumericConfig;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.enums.ConditionOperator;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.enums.ParallelJoinStrategy;
import com.cudx.cloud.workflow.enums.TaskTimeoutAction;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;

import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 工作流 DAG 图结构统一校验器。
 * <p>
 * 作为发布门禁与新实例发起门禁的唯一真相源，拦截无可达结束节点、结束节点带出边、断头节点、
 * 目标缺失连线、未接线条件分支、互斥分支直连 {@code JOIN(ALL)}、无显式 {@code JOIN} 的并发扇入以及有向环。
 */
public final class WorkflowGraphValidator {

    private WorkflowGraphValidator() {
    }

    /**
     * 基础画布校验（保存草稿/发布/发起前置）：必须包含至少一个节点且存在开始节点（START）。
     *
     * @param graph 已解析的流程图对象
     */
    public static void validateBasic(WorkflowGraph graph) {
        if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
            // 流程画布至少需要包含一个节点
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_EMPTY_NODES);
        }
        if (graph.nodes().stream().anyMatch(node -> node == null)) {
            // 画布存在空节点
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_INVALID_NODE, "-");
        }
        if (graph.edges() != null && graph.edges().stream().anyMatch(edge -> edge == null)) {
            // 画布存在空连线
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_INVALID_EDGE, "-");
        }
        if (graph.findStartNode() == null) {
            // 流程画布必须包含一个开始节点（START）
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_START_NODE_REQUIRED);
        }
    }

    /**
     * 严格发布与新实例发起图结构校验：供流程定义发布与新实例发起共同复用，防止旧缺陷发布版本绕过门禁。
     *
     * @param graph 已解析的流程图对象
     */
    public static void validateForPublish(WorkflowGraph graph) {
        validateBasic(graph);
        WorkflowGraph.WorkflowNode startNode = graph.findStartNode();

        Set<String> validNodeIds = new LinkedHashSet<>();
        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node.id() == null || node.id().isBlank()
                    || Arrays.stream(WorkflowNodeType.values()).noneMatch(type -> type.name().equalsIgnoreCase(node.type()))) {
                // 画布存在空标识或不支持的节点类型
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_INVALID_NODE, node.id());
            }
            if (!validNodeIds.add(node.id())) {
                // 流程画布存在重复的节点标识【{0}】，请修正后再发布
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_DUPLICATE_NODE_ID, node.id());
            }
            if (node != startNode && WorkflowNodeType.START.name().equalsIgnoreCase(node.type())) {
                // 流程画布只能包含一个开始节点
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_MULTIPLE_STARTS);
            }
        }

        Set<String> reachable = collectReachableNodeIds(graph, startNode.id(), validNodeIds);
        boolean hasReachableEndNode = graph.nodes().stream()
                .anyMatch(n -> n != null
                        && n.id() != null
                        && reachable.contains(n.id())
                        && WorkflowNodeType.END.name().equalsIgnoreCase(n.type()));
        if (!hasReachableEndNode) {
            // 流程画布必须包含至少一个结束节点（END）
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_END_NODE_REQUIRED);
        }

        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node == null || node.id() == null || !reachable.contains(node.id())) {
                continue;
            }
            String nodeDisplay = (node.label() != null && !node.label().isBlank()) ? node.label() : node.id();
            List<WorkflowGraph.WorkflowEdge> outgoing = graph.findOutgoingEdges(node.id(), null);
            if (WorkflowNodeType.END.name().equalsIgnoreCase(node.type())) {
                if (!outgoing.isEmpty()) {
                    // 结束节点【{0}】不允许连接下游节点，请移除其出边
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_END_NODE_OUTGOING_FORBIDDEN,
                            nodeDisplay
                    );
                }
                continue;
            }
            for (WorkflowGraph.WorkflowEdge edge : outgoing) {
                if (edge.target() == null || edge.target().isBlank() || !validNodeIds.contains(edge.target())) {
                    // 流程节点【{0}】的下游连线指向了不存在的目标节点【{1}】
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_EDGE_TARGET_MISSING,
                            nodeDisplay,
                            edge.target() != null ? edge.target() : ""
                    );
                }
            }
            if (WorkflowNodeType.CONDITION.name().equalsIgnoreCase(node.type())) {
                validateConditionNodeBranches(graph, node, nodeDisplay);
            } else if (outgoing.isEmpty()) {
                // 流程节点【{0}】缺少下游连线，请连接至后续节点或结束节点
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_DANGLING_NODE, nodeDisplay);
            }
            if (WorkflowNodeType.APPROVAL.name().equalsIgnoreCase(node.type())) {
                validateStrategy(node, "approvalMode", ApprovalMode.values());
                validateStrategy(node, "timeoutAction", TaskTimeoutAction.values());
                validateStrategy(node, "rejectStrategy", RejectStrategy.values());
                validateApprovalNumbers(node.safeConfig(), nodeDisplay);
                validateReturnTargets(graph, node);
            }
            if (WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
                validateStrategy(node, "mode", ParallelGatewayMode.values());
                if (isParallelJoinNode(node)) {
                    validateStrategy(node, "joinStrategy", ParallelJoinStrategy.values());
                }
            }
            if (isAllJoinNode(node)) {
                validateAllJoinReachability(graph, node, reachable, nodeDisplay);
                assertNoMutuallyExclusiveJoinInputs(graph, startNode.id(), node, validNodeIds);
            }
        }
        assertNoCyclesInReachableGraph(graph, startNode.id(), validNodeIds);

        FanInCheckContext fanInCtx = new FanInCheckContext(graph, startNode.id(), validNodeIds, reachable);
        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node == null || node.id() == null || !reachable.contains(node.id())) {
                continue;
            }
            if (isParallelJoinNode(node)) {
                continue;
            }
            String nodeDisplay = (node.label() != null && !node.label().isBlank()) ? node.label() : node.id();
            assertNoConcurrentFanInWithoutJoin(fanInCtx, node, nodeDisplay);
        }
    }

    /**
     * 校验条件分支节点的分支配置完整性：必须配置非空分支列表、每条分支具备唯一非空分支 ID、
     * 恰有一个默认分支、所有分支均已连接下游节点，且非默认分支满足运算符与参数契约。
     *
     * @param graph       流程图模型
     * @param node        条件节点定义
     * @param nodeDisplay 节点展示名（用于报错提示）
     */
    private static void validateConditionNodeBranches(
            WorkflowGraph graph,
            WorkflowGraph.WorkflowNode node,
            String nodeDisplay
    ) {
        Object rawBranches = node.safeConfig().get("branches");
        if (!(rawBranches instanceof List<?> branches) || branches.isEmpty()) {
            // 条件分支节点【{0}】至少需要配置一条条件分支与默认分支
            throw BusinessException.of(
                    WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCHES_REQUIRED,
                    nodeDisplay
            );
        }
        Set<String> seenBranchIds = new LinkedHashSet<>();
        int defaultBranchCount = 0;
        // 第一轮：校验分支项非空、分支 ID 非空且唯一、默认分支唯一性与所有分支均已连接下游
        for (int i = 0; i < branches.size(); i++) {
            Object item = branches.get(i);
            if (!(item instanceof Map<?, ?> branchMap)) {
                // 条件分支节点【{0}】的第 {1} 条分支缺少有效的分支标识，请修正后再发布
                throw BusinessException.of(
                        WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_ID_REQUIRED,
                        nodeDisplay,
                        i + 1
                );
            }
            Object rawId = branchMap.get("id");
            String branchId = rawId != null ? String.valueOf(rawId).trim() : "";
            if (branchId.isBlank()) {
                // 条件分支节点【{0}】的第 {1} 条分支缺少有效的分支标识，请修正后再发布
                throw BusinessException.of(
                        WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_ID_REQUIRED,
                        nodeDisplay,
                        i + 1
                );
            }
            if (!seenBranchIds.add(branchId)) {
                // 条件分支节点【{0}】存在重复的分支标识【{1}】，请修正后再发布
                throw BusinessException.of(
                        WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_DUPLICATE_ID,
                        nodeDisplay,
                        branchId
                );
            }
            if (Boolean.TRUE.equals(branchMap.get("isDefault"))) {
                defaultBranchCount++;
                if (defaultBranchCount > 1) {
                    // 条件分支节点【{0}】只能配置一个默认分支
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_DEFAULT_BRANCH_DUPLICATE,
                            nodeDisplay
                    );
                }
            }
            Object rawLabel = branchMap.get("label");
            String branchLabel = (rawLabel != null && !String.valueOf(rawLabel).isBlank())
                    ? String.valueOf(rawLabel).trim()
                    : branchId;
            List<WorkflowGraph.WorkflowEdge> matched = graph.findOutgoingEdges(node.id(), branchId);
            if (matched.isEmpty()) {
                // 条件分支节点【{0}】的分支【{1}】未连接下游节点
                throw BusinessException.of(
                        WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_UNCONNECTED,
                        nodeDisplay,
                        branchLabel
                );
            }
        }
        if (defaultBranchCount == 0) {
            // 条件分支节点【{0}】必须配置一个默认分支作为未命中兜底
            throw BusinessException.of(
                    WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_DEFAULT_BRANCH_REQUIRED,
                    nodeDisplay
            );
        }
        for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(node.id(), null)) {
            if (!seenBranchIds.contains(edge.sourceHandle())) {
                // 条件节点存在指向已删除分支的连线
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_INVALID_EDGE, nodeDisplay);
            }
        }
        // 第二轮：校验非默认分支的变量路径、运算符与比较值参数契约
        for (Object item : branches) {
            if (!(item instanceof Map<?, ?> branchMap) || Boolean.TRUE.equals(branchMap.get("isDefault"))) {
                continue;
            }
            Object rawId = branchMap.get("id");
            String branchId = rawId != null ? String.valueOf(rawId).trim() : "";
            Object rawLabel = branchMap.get("label");
            String branchLabel = (rawLabel != null && !String.valueOf(rawLabel).isBlank())
                    ? String.valueOf(rawLabel).trim()
                    : branchId;
            validateConditionBranchParameters(branchMap, nodeDisplay, branchLabel);
        }
    }

    /**
     * 未填写策略可沿用默认值，显式传入的未知策略不能在运行时被替换。
     *
     * @param node 当前节点
     * @param key 配置键
     * @param options 允许的策略
     */
    private static void validateStrategy(WorkflowGraph.WorkflowNode node, String key, Enum<?>[] options) {
        Object raw = node.safeConfig().get(key);
        String value = raw == null ? "" : raw.toString().trim();
        if (!value.isEmpty() && Arrays.stream(options).noneMatch(option -> option.name().equalsIgnoreCase(value))) {
            // 节点配置了不支持的策略，请检查审批或并行设置
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_INVALID_STRATEGY, node.id(), value);
        }
    }

    /**
     * 校验审批数值，避免执行时因解析失败丢失截止时间或改变会签门槛。
     *
     * @param config 审批配置
     * @param nodeDisplay 节点名称
     */
    private static void validateApprovalNumbers(Map<String, Object> config, String nodeDisplay) {
        for (String key : List.of("timeoutHours", "remindHours")) {
            Object raw = config.get(key);
            if (raw != null && ApprovalNumericConfig.parseInteger(raw).orElse(-1) < 0) {
                // 超时和提醒时长必须为非负整数小时
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_APPROVAL_HOURS, nodeDisplay);
            }
        }
        Object ratio = config.get("passRatio");
        if (ratio != null && ApprovalMode.ALL.name().equalsIgnoreCase(String.valueOf(config.get("approvalMode")).trim())) {
            int percent = ApprovalNumericConfig.parseInteger(ratio).orElse(0);
            if (percent < 1 || percent > ApprovalNumericConfig.FULL_PERCENT) {
                // 会签通过比例必须是 1 至 100 的整数
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_APPROVAL_RATIO, nodeDisplay);
            }
        }
    }

    /**
     * 校验非默认条件分支的变量路径、运算符及比较值参数：拒绝未知运算符（保留历史符号别名，未填写默认 {@code EQ}），
     * 单参数运算符（{@code EMPTY}/{@code NOT_EMPTY}）允许比较值为空，其余二元运算符要求非空比较值。
     *
     * @param branchMap   单个分支配置映射
     * @param nodeDisplay 节点展示名
     * @param branchLabel 分支展示名
     */
    private static void validateConditionBranchParameters(
            Map<?, ?> branchMap,
            String nodeDisplay,
            String branchLabel
    ) {
        Object rawExpr = branchMap.get("expression");
        String expression = rawExpr instanceof String text ? text.trim() : "";
        if (expression.isEmpty()) {
            // 条件分支节点【{0}】的分支【{1}】缺少变量路径，请配置后再发布
            throw BusinessException.of(
                    WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_EXPRESSION_REQUIRED,
                    nodeDisplay,
                    branchLabel
            );
        }
        String path = expression.startsWith("{{") && expression.endsWith("}}")
                ? expression.substring(2, expression.length() - 2).trim() : expression;
        String[] segments = path.split("\\.", -1);
        // 所有来源共用路径解析器，残缺模板也不能被当作动态变量放行。
        for (String segment : segments) {
            if (segment.isBlank() || !segment.equals(segment.strip()) || segment.contains("{") || segment.contains("}")) {
                // 条件变量路径格式错误，请检查模板括号、空段和段首尾空白
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_CONDITION_PATH_INVALID, nodeDisplay, branchLabel);
            }
        }
        Object rawOp = branchMap.get("operator");
        Optional<ConditionOperator> parsedOp = ConditionOperator.parseOrDefaultWhenBlank(rawOp);
        if (parsedOp.isEmpty()) {
            String unknownOp = String.valueOf(rawOp).trim();
            // 条件分支节点【{0}】的分支【{1}】使用了不支持的运算符【{2}】，请修正后再发布
            throw BusinessException.of(
                    WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_OPERATOR_UNSUPPORTED,
                    nodeDisplay,
                    branchLabel,
                    unknownOp
            );
        }
        ConditionOperator operator = parsedOp.get();
        if (!operator.requiresComparisonValue()) {
            return;
        }
        Object rawValue = branchMap.get("value");
        String value = rawValue != null ? String.valueOf(rawValue).trim() : "";
        if (value.isEmpty()) {
            // 条件分支节点【{0}】的分支【{1}】使用运算符【{2}】时必须配置比较值
            throw BusinessException.of(
                    WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_VALUE_REQUIRED,
                    nodeDisplay,
                    branchLabel,
                    operator.name()
            );
        }
    }

    /**
     * 校验全量汇聚节点（JOIN ALL）的每一条入边源节点均从起始节点可达，防止死锁。
     *
     * @param graph       流程图模型
     * @param joinNode    全量汇聚节点
     * @param reachable   从 START 可达的节点 ID 集合
     * @param nodeDisplay 节点展示名
     */
    private static void validateAllJoinReachability(
            WorkflowGraph graph,
            WorkflowGraph.WorkflowNode joinNode,
            Set<String> reachable,
            String nodeDisplay
    ) {
        List<WorkflowGraph.WorkflowEdge> incoming = graph.findIncomingEdges(joinNode.id());
        for (WorkflowGraph.WorkflowEdge edge : incoming) {
            if (edge.source() == null || !reachable.contains(edge.source())) {
                // 并行汇聚节点【{0}】存在不可达的上游分支，无法完成汇聚
                throw BusinessException.of(
                        WorkflowErrorCode.DEFINITION_GRAPH_JOIN_INCOMING_UNREACHABLE,
                        nodeDisplay
                );
            }
        }
    }

    /**
     * 校验条件节点的每个通向全量汇聚的出口均可覆盖所有受该条件制约的入边。
     *
     * @param graph        流程图模型
     * @param startNodeId  起始节点 ID
     * @param joinNode     全量汇聚节点定义
     * @param validNodeIds 画布中有效节点 ID 集合
     */
    private static void assertNoMutuallyExclusiveJoinInputs(
            WorkflowGraph graph,
            String startNodeId,
            WorkflowGraph.WorkflowNode joinNode,
            Set<String> validNodeIds
    ) {
        Set<String> joinSources = new LinkedHashSet<>();
        for (WorkflowGraph.WorkflowEdge edge : graph.findIncomingEdges(joinNode.id())) {
            if (edge != null && edge.source() != null && !edge.source().isBlank()) {
                joinSources.add(edge.source());
            }
        }
        if (joinSources.size() <= 1) {
            return;
        }
        String joinDisplay = (joinNode.label() != null && !joinNode.label().isBlank())
                ? joinNode.label()
                : joinNode.id();

        for (WorkflowGraph.WorkflowNode condNode : graph.nodes()) {
            if (condNode == null || condNode.id() == null
                    || !WorkflowNodeType.CONDITION.name().equalsIgnoreCase(condNode.type())
                    || !hasConfiguredConditionBranches(condNode)) {
                continue;
            }
            Set<String> bypassReachable = collectReachableSkippingNode(graph, startNodeId, condNode.id(), validNodeIds);
            Map<String, Set<String>> branchReachability = collectConditionBranchReachability(graph, condNode.id(), validNodeIds);
            if (branchReachability.size() <= 1) {
                continue;
            }

            // 逐个出口检查。某个出口能集齐全部入边，并不代表其余出口也能完成汇聚。
            Set<String> directBranches = new LinkedHashSet<>();
            for (WorkflowGraph.WorkflowEdge edge : graph.findIncomingEdges(joinNode.id())) {
                if (condNode.id().equals(edge.source())) {
                    directBranches.add(edge.sourceHandle());
                }
            }
            Set<String> dependentSources = new LinkedHashSet<>(joinSources);
            dependentSources.removeAll(bypassReachable);
            dependentSources.remove(condNode.id());
            for (Map.Entry<String, Set<String>> branch : branchReachability.entrySet()) {
                Set<String> reached = branch.getValue();
                // 即使当前出口直接结束，独立并行路径仍可能抵达汇聚并等待本分支。
                if (!reached.contains(joinNode.id()) && !bypassReachable.contains(joinNode.id())) {
                    continue;
                }
                // 条件节点直接连入汇聚时，必须命中相应连线的分支句柄。
                if ((!directBranches.isEmpty() && !directBranches.contains(branch.getKey()))
                        || !reached.containsAll(dependentSources)) {
                    String condDisplay = (condNode.label() != null && !condNode.label().isBlank())
                            ? condNode.label()
                            : condNode.id();
                    // 并行汇聚节点【{0}】包含来自条件节点【{1}】的互斥入边分支，无法同时到达；请先使用任一汇聚（ANY）合流后再接入全量汇聚（ALL）
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_JOIN_MUTUALLY_EXCLUSIVE_BRANCHES,
                            joinDisplay,
                            condDisplay
                    );
                }
            }
        }
    }

    /**
     * 并发扇入校验上下文，聚合图结构与可达节点集合以避免重复计算。
     *
     * @param graph        流程图模型
     * @param startNodeId  开始节点 ID
     * @param validNodeIds 画布中有效节点 ID 集合
     * @param reachable    从开始节点可达的节点 ID 集合
     */
    private record FanInCheckContext(
            WorkflowGraph graph,
            String startNodeId,
            Set<String> validNodeIds,
            Set<String> reachable
    ) {}

    /**
     * 校验非并行汇聚（非 JOIN）、非结束（非 END）节点不存在可并发到达的多条入边。
     *
     * @param ctx           并发扇入校验上下文
     * @param targetNode    待校验的目标节点
     * @param targetDisplay 目标节点展示名（用于报错提示）
     */
    private static void assertNoConcurrentFanInWithoutJoin(
            FanInCheckContext ctx,
            WorkflowGraph.WorkflowNode targetNode,
            String targetDisplay
    ) {
        List<WorkflowGraph.WorkflowEdge> reachableIncoming = new ArrayList<>();
        for (WorkflowGraph.WorkflowEdge edge : ctx.graph().findIncomingEdges(targetNode.id())) {
            if (edge != null && edge.source() != null && ctx.reachable().contains(edge.source())) {
                reachableIncoming.add(edge);
            }
        }
        if (reachableIncoming.size() <= 1) {
            return;
        }
        for (int i = 0; i < reachableIncoming.size(); i++) {
            for (int j = i + 1; j < reachableIncoming.size(); j++) {
                if (!areIncomingEdgesMutuallyExclusive(ctx, reachableIncoming.get(i), reachableIncoming.get(j))) {
                    // 流程节点【{0}】存在可并发到达的多条上游入边，请先使用并行汇聚节点（JOIN）合流后再连接
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_CONCURRENT_FAN_IN_REQUIRES_JOIN,
                            targetDisplay
                    );
                }
            }
        }
    }

    /**
     * 判断指向同一目标节点的两条入边是否严格互斥（来自同一条件节点的不同分支且不存在绕过该条件节点的旁路）。
     *
     * @param ctx    扇入校验上下文
     * @param first  第一条入边
     * @param second 第二条入边
     * @return 严格互斥返回 true，否则返回 false
     */
    private static boolean areIncomingEdgesMutuallyExclusive(
            FanInCheckContext ctx,
            WorkflowGraph.WorkflowEdge first,
            WorkflowGraph.WorkflowEdge second
    ) {
        String s1 = first.source();
        String s2 = second.source();
        if (s1.equals(s2)) {
            WorkflowGraph.WorkflowNode srcNode = ctx.graph().findNode(s1);
            if (srcNode != null
                    && WorkflowNodeType.CONDITION.name().equalsIgnoreCase(srcNode.type())
                    && hasConfiguredConditionBranches(srcNode)) {
                String h1 = first.sourceHandle() != null ? first.sourceHandle().trim() : "";
                String h2 = second.sourceHandle() != null ? second.sourceHandle().trim() : "";
                return !h1.isBlank() && !h2.isBlank() && !h1.equals(h2);
            }
            return false;
        }
        for (WorkflowGraph.WorkflowNode condNode : ctx.graph().nodes()) {
            if (condNode == null || condNode.id() == null
                    || !WorkflowNodeType.CONDITION.name().equalsIgnoreCase(condNode.type())
                    || !hasConfiguredConditionBranches(condNode)) {
                continue;
            }
            Set<String> bypassReachable = collectReachableSkippingNode(
                    ctx.graph(), ctx.startNodeId(), condNode.id(), ctx.validNodeIds());
            if (bypassReachable.contains(s1) || bypassReachable.contains(s2)) {
                continue;
            }
            Map<String, Set<String>> branchReachability = collectConditionBranchReachability(
                    ctx.graph(), condNode.id(), ctx.validNodeIds());
            Set<String> branches1 = new LinkedHashSet<>();
            Set<String> branches2 = new LinkedHashSet<>();
            for (Map.Entry<String, Set<String>> entry : branchReachability.entrySet()) {
                if (entry.getValue().contains(s1)) {
                    branches1.add(entry.getKey());
                }
                if (entry.getValue().contains(s2)) {
                    branches2.add(entry.getKey());
                }
            }
            if (!branches1.isEmpty() && !branches2.isEmpty()) {
                boolean disjoint = true;
                for (String b : branches1) {
                    if (branches2.contains(b)) {
                        disjoint = false;
                        break;
                    }
                }
                if (disjoint) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 判断条件节点是否配置了至少一条有效分支（带非空 {@code id}）。
     * <p>
     * 与 {@link com.cudx.cloud.workflow.engine.executor.ConditionNodeExecutor} 运行时语义对齐：
     * 未配置有效分支的条件节点在运行时会沿全部出边并发透传，不能按互斥分支网关处理。
     *
     * @param condNode 条件节点定义
     * @return 配置了至少一条带非空 id 的有效分支返回 true，否则返回 false
     */
    private static boolean hasConfiguredConditionBranches(WorkflowGraph.WorkflowNode condNode) {
        if (condNode == null) {
            return false;
        }
        Object rawBranches = condNode.safeConfig().get("branches");
        if (!(rawBranches instanceof List<?> branches) || branches.isEmpty()) {
            return false;
        }
        for (Object item : branches) {
            if (!(item instanceof Map<?, ?> branchMap)) {
                continue;
            }
            Object rawId = branchMap.get("id");
            if (rawId != null && !String.valueOf(rawId).trim().isBlank()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断给定节点是否为并行汇聚（JOIN）网关节点。
     *
     * @param node 流程图节点
     * @return 为 PARALLEL 且模式为 JOIN 返回 true
     */
    private static boolean isParallelJoinNode(WorkflowGraph.WorkflowNode node) {
        if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
            return false;
        }
        return ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.JOIN;
    }

    /**
     * 广度优先计算绕过指定节点后从起点仍可达的节点集合，用于判断是否存在绕开条件网关的旁路。
     *
     * @param graph        流程图模型
     * @param startNodeId  遍历起点节点 ID
     * @param skipNodeId   需要绕过的节点 ID
     * @param validNodeIds 画布有效节点 ID 集合
     * @return 绕过目标节点后的可达节点 ID 集合
     */
    private static Set<String> collectReachableSkippingNode(
            WorkflowGraph graph,
            String startNodeId,
            String skipNodeId,
            Set<String> validNodeIds
    ) {
        Set<String> visited = new LinkedHashSet<>();
        if (startNodeId == null || startNodeId.equals(skipNodeId)) {
            return visited;
        }
        Deque<String> queue = new ArrayDeque<>();
        queue.add(startNodeId);
        visited.add(startNodeId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(current, null)) {
                String target = edge.target();
                if (target != null && !target.equals(skipNodeId)
                        && validNodeIds.contains(target) && visited.add(target)) {
                    queue.add(target);
                }
            }
        }
        return visited;
    }

    /**
     * 按条件节点的各出边句柄分别计算每条条件分支正向可达的下游节点集合。
     *
     * @param graph        流程图模型
     * @param condNodeId   条件节点 ID
     * @param validNodeIds 画布有效节点 ID 集合
     * @return 分支键到可达节点集合的映射
     */
    private static Map<String, Set<String>> collectConditionBranchReachability(
            WorkflowGraph graph,
            String condNodeId,
            Set<String> validNodeIds
    ) {
        Map<String, List<String>> branchStarts = new LinkedHashMap<>();
        int idx = 0;
        for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(condNodeId, null)) {
            if (edge.target() == null || !validNodeIds.contains(edge.target())) {
                continue;
            }
            String key = (edge.sourceHandle() != null && !edge.sourceHandle().isBlank())
                    ? edge.sourceHandle().trim()
                    : "__edge_" + idx;
            idx++;
            branchStarts.computeIfAbsent(key, k -> new ArrayList<>()).add(edge.target());
        }
        Map<String, Set<String>> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : branchStarts.entrySet()) {
            Set<String> reached = new LinkedHashSet<>();
            Deque<String> queue = new ArrayDeque<>();
            for (String target : entry.getValue()) {
                if (reached.add(target)) {
                    queue.add(target);
                }
            }
            while (!queue.isEmpty()) {
                String current = queue.poll();
                for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(current, null)) {
                    String next = edge.target();
                    if (next != null && validNodeIds.contains(next) && reached.add(next)) {
                        queue.add(next);
                    }
                }
            }
            result.put(entry.getKey(), reached);
        }
        return result;
    }

    /**
     * 发布时检查指定退回目标和受限自选范围，避免运行时只剩不可办理的退回选项。
     *
     * @param graph 流程图
     * @param node 审批节点
     */
    private static void validateReturnTargets(WorkflowGraph graph, WorkflowGraph.WorkflowNode node) {
        Map<String, Object> config = node.safeConfig();
        RejectStrategy strategy = RejectStrategy.parseOrDefault(config.get("rejectStrategy"));
        if (strategy == RejectStrategy.SPECIFIC) {
            Object raw = config.get("rejectTargetNodeId");
            if (raw == null || raw.toString().isBlank()) {
                // 当前节点配置了驳回到指定节点，但未指定目标节点
                throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_FIXED_TARGET_UNCONFIGURED);
            }
            if (!returnTargetIds(graph, node.id()).contains(raw.toString().trim())) {
                // 当前审批节点不允许驳回至该目标节点
                throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_NOT_ALLOWED);
            }
        } else if (strategy == RejectStrategy.USER_SELECT
                && config.get("rejectSelectableNodeIds") instanceof List<?> targets && !targets.isEmpty()) {
            Set<String> allowed = returnTargetIds(graph, node.id());
            if (targets.stream().anyMatch(id -> !(id instanceof String value) || !allowed.contains(value.trim()))) {
                // 当前审批节点不允许驳回至该目标节点
                throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_NOT_ALLOWED);
            }
        }
    }

    /**
     * 退回会取消全部并行待办，只能选择可重新派发所有必需分支的上游人工节点或起点。
     *
     * @param graph 流程图
     * @param currentId 当前审批节点标识
     * @return 可安全退回的上游节点标识
     */
    public static Set<String> returnTargetIds(WorkflowGraph graph, String currentId) {
        Set<String> candidates = graph.findAncestorNodeIds(currentId);
        candidates.removeIf(id -> {
            WorkflowGraph.WorkflowNode node = graph.findNode(id);
            return node == null || !(WorkflowNodeType.START.name().equalsIgnoreCase(node.type())
                    || WorkflowNodeType.APPROVAL.name().equalsIgnoreCase(node.type()));
        });
        for (WorkflowGraph.WorkflowNode join : graph.nodes()) {
            if (!isAllJoinNode(join)) {
                continue;
            }
            // 能到达该汇聚的目标，必须也是每条入边来源的上游（或来源自身）。
            Set<String> unsafe = graph.findAncestorNodeIds(join.id());
            unsafe.retainAll(candidates);
            if (unsafe.isEmpty()) {
                continue;
            }
            for (WorkflowGraph.WorkflowEdge edge : graph.findIncomingEdges(join.id())) {
                Set<String> upstream = graph.findAncestorNodeIds(edge.source());
                upstream.add(edge.source());
                candidates.removeIf(id -> unsafe.contains(id) && !upstream.contains(id));
            }
        }
        return candidates;
    }

    /**
     * 从指定起点广度优先遍历收集所有正向可达的有效节点 ID。
     *
     * @param graph        流程图模型
     * @param startNodeId  起点节点 ID
     * @param validNodeIds 画布有效节点 ID 集合
     * @return 可达节点 ID 集合
     */
    private static Set<String> collectReachableNodeIds(
            WorkflowGraph graph,
            String startNodeId,
            Set<String> validNodeIds
    ) {
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(startNodeId);
        visited.add(startNodeId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(current, null)) {
                if (edge.target() != null && validNodeIds.contains(edge.target()) && visited.add(edge.target())) {
                    queue.add(edge.target());
                }
            }
        }
        return visited;
    }

    /**
     * 对从起点可达的子图执行深度优先环路检测，发现有向环时抛出业务异常。
     *
     * @param graph        流程图模型
     * @param startNodeId  起点节点 ID
     * @param validNodeIds 画布有效节点 ID 集合
     */
    private static void assertNoCyclesInReachableGraph(
            WorkflowGraph graph,
            String startNodeId,
            Set<String> validNodeIds
    ) {
        CycleCheckState state = new CycleCheckState(validNodeIds, new LinkedHashSet<>(), new LinkedHashSet<>());
        dfsCheckCycle(graph, startNodeId, state);
    }

    /**
     * 有向图三色 DFS 环路检测状态容器。
     *
     * @param validNodeIds 画布有效节点 ID 集合
     * @param visiting     当前递归栈中的灰色节点集合
     * @param visited      已完成探索的黑色节点集合
     */
    private record CycleCheckState(Set<String> validNodeIds, Set<String> visiting, Set<String> visited) {}

    /**
     * 深度优先递归检测有向环，若当前节点已在访问栈中则立即报错。
     *
     * @param graph  流程图模型
     * @param nodeId 当前访问的节点 ID
     * @param state  环路检测状态
     */
    private static void dfsCheckCycle(WorkflowGraph graph, String nodeId, CycleCheckState state) {
        if (nodeId == null || state.visited().contains(nodeId)) {
            return;
        }
        if (!state.visiting().add(nodeId)) {
            WorkflowGraph.WorkflowNode cycleNode = graph.findNode(nodeId);
            String display = (cycleNode != null && cycleNode.label() != null && !cycleNode.label().isBlank())
                    ? cycleNode.label()
                    : nodeId;
            // 流程画布存在循环连线（节点【{0}】形成回路），请移除回路后再发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_CYCLE_DETECTED, display);
        }
        for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(nodeId, null)) {
            String target = edge.target();
            if (target != null && state.validNodeIds().contains(target)) {
                dfsCheckCycle(graph, target, state);
            }
        }
        state.visiting().remove(nodeId);
        state.visited().add(nodeId);
    }

    /**
     * 判断给定节点是否为全量汇聚（JOIN ALL）并行网关节点。
     *
     * @param node 流程图节点
     * @return 为 PARALLEL 且为非 ANY 的 JOIN 模式时返回 true
     */
    private static boolean isAllJoinNode(WorkflowGraph.WorkflowNode node) {
        if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
            return false;
        }
        if (ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) != ParallelGatewayMode.JOIN) {
            return false;
        }
        return ParallelJoinStrategy.parseOrDefault(node.safeConfig().get("joinStrategy")) != ParallelJoinStrategy.ANY;
    }
}
