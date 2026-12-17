package com.cudx.cloud.workflow.engine.executor;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 并行分叉与汇聚网关执行器（PARALLEL）。
 * <ul>
 *     <li>{@code mode = FORK}：并行分叉网关，向所有下游出边广播推进；</li>
 *     <li>{@code mode = JOIN}：并行汇聚网关，支持 {@code ALL}（全部入边分支到达后推进）与 {@code ANY}（任一到达即推进），并防止重复触发下游。</li>
 * </ul>
 */
@Component
public class ParallelNodeExecutor implements NodeExecutor {

    private final WfNodeExecutionMapper nodeExecutionMapper;

    public ParallelNodeExecutor(WfNodeExecutionMapper nodeExecutionMapper) {
        this.nodeExecutionMapper = nodeExecutionMapper;
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.PARALLEL;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        String mode = asUpper(config.get("mode"), "FORK");
        if (!"JOIN".equals(mode)) {
            List<WorkflowGraph.WorkflowEdge> outgoing = context.graph().findOutgoingEdges(context.node().id(), null);
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("mode", "FORK");
            output.put("branchCount", outgoing.size());
            return NodeExecutionResult.continueWith(output);
        }

        // JOIN 模式：如果当前汇聚节点之前已经完成并推进过下游，则后续到达的分支静默忽略，防止重复触发
        long alreadyCompleted = nodeExecutionMapper.selectCount(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, context.instance().getId())
                        .eq(WfNodeExecutionEntity::getNodeId, context.node().id())
                        .eq(WfNodeExecutionEntity::getStatus, "COMPLETED")
        );
        if (alreadyCompleted > 0) {
            return NodeExecutionResult.waitJoin(Map.of("mode", "JOIN", "status", "ALREADY_JOINED"));
        }

        String joinStrategy = asUpper(config.get("joinStrategy"), "ALL");
        List<WorkflowGraph.WorkflowEdge> incomingEdges = context.graph().findIncomingEdges(context.node().id());
        Set<String> requiredSources = incomingEdges.stream()
                .map(WorkflowGraph.WorkflowEdge::source)
                .collect(Collectors.toSet());

        if ("ANY".equals(joinStrategy) || requiredSources.size() <= 1) {
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("mode", "JOIN");
            output.put("joinStrategy", joinStrategy);
            output.put("arrivedBranches", 1);
            output.put("requiredBranches", requiredSources.size());
            return NodeExecutionResult.continueWith(output);
        }

        List<WfNodeExecutionEntity> completedExecs = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, context.instance().getId())
                        .in(WfNodeExecutionEntity::getNodeId, requiredSources)
                        .eq(WfNodeExecutionEntity::getStatus, "COMPLETED")
        );
        Set<String> completedSourceIds = completedExecs.stream()
                .map(WfNodeExecutionEntity::getNodeId)
                .collect(Collectors.toSet());

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("mode", "JOIN");
        output.put("joinStrategy", "ALL");
        output.put("arrivedBranches", completedSourceIds.size());
        output.put("requiredBranches", requiredSources.size());

        if (completedSourceIds.size() < requiredSources.size()) {
            return NodeExecutionResult.waitJoin(output);
        }
        return NodeExecutionResult.continueWith(output);
    }

    private String asUpper(Object raw, String defaultVal) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return defaultVal;
        }
        return String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
    }
}
