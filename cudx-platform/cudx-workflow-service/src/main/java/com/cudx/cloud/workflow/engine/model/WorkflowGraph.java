package com.cudx.cloud.workflow.engine.model;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 流程画布 DAG 完整结构定义（对应 {@code graph_json}）。
 *
 * @param nodes 节点列表
 * @param edges 连线列表
 */
public record WorkflowGraph(
        List<WorkflowNode> nodes,
        List<WorkflowEdge> edges
) {
    /**
     * 查找指定 ID 的节点定义。
     *
     * @param nodeId 节点 ID
     * @return 节点定义，不存在返回 null
     */
    public WorkflowNode findNode(String nodeId) {
        if (nodes == null || nodeId == null) {
            return null;
        }
        return nodes.stream().filter(n -> nodeId.equals(n.id())).findFirst().orElse(null);
    }

    /**
     * 查找起始节点（type = START）。
     *
     * @return 起始节点，不存在返回 null
     */
    public WorkflowNode findStartNode() {
        if (nodes == null) {
            return null;
        }
        return nodes.stream()
                .filter(n -> WorkflowNodeType.START.name().equalsIgnoreCase(n.type()))
                .findFirst().orElse(null);
    }

    /**
     * 获取指定节点发出的全部后继边；若传入 {@code sourceHandle} 则按分支句柄精确过滤。
     *
     * @param sourceNodeId 源节点 ID
     * @param sourceHandle 分支句柄（可为空）
     * @return 匹配的后继边列表
     */
    public List<WorkflowEdge> findOutgoingEdges(String sourceNodeId, String sourceHandle) {
        if (edges == null || sourceNodeId == null) {
            return List.of();
        }
        return edges.stream()
                .filter(e -> sourceNodeId.equals(e.source()))
                .filter(e -> sourceHandle == null || sourceHandle.isBlank()
                        || sourceHandle.equals(e.sourceHandle()))
                .toList();
    }

    /**
     * 获取指向指定节点的全部前驱入边（用于并行汇聚网关判断上游分支数）。
     *
     * @param targetNodeId 目标节点 ID
     * @return 前驱入边列表
     */
    public List<WorkflowEdge> findIncomingEdges(String targetNodeId) {
        if (edges == null || targetNodeId == null) {
            return List.of();
        }
        return edges.stream()
                .filter(e -> targetNodeId.equals(e.target()))
                .toList();
    }

    /**
     * 沿入边反向遍历（BFS），获取严格位于指定节点上游的全部祖先节点 ID 集合（不含自身）。
     *
     * @param nodeId 当前节点 ID
     * @return 上游祖先节点 ID 集合
     */
    public Set<String> findAncestorNodeIds(String nodeId) {
        Set<String> ancestors = new LinkedHashSet<>();
        if (edges == null || nodeId == null || nodeId.isBlank()) {
            return ancestors;
        }
        Deque<String> queue = new ArrayDeque<>();
        queue.add(nodeId);
        while (!queue.isEmpty()) {
            String curr = queue.poll();
            for (WorkflowEdge edge : edges) {
                if (curr.equals(edge.target()) && edge.source() != null && !edge.source().equals(nodeId)) {
                    if (ancestors.add(edge.source())) {
                        queue.add(edge.source());
                    }
                }
            }
        }
        return ancestors;
    }

    /**
     * 单个画布节点定义。
     *
     * @param id       节点唯一 ID
     * @param type     节点类型（START / END / APPROVAL / CONDITION / AI_LLM 等）
     * @param label    节点显示名称
     * @param position 画布坐标（x / y）
     * @param config   节点专有配置属性
     */
    public record WorkflowNode(
            String id,
            String type,
            String label,
            Map<String, Object> position,
            Map<String, Object> config
    ) {
        public Map<String, Object> safeConfig() {
            return config != null ? config : Map.of();
        }
    }

    /**
     * 画布有向边定义。
     *
     * @param id           边 ID
     * @param source       源节点 ID
     * @param target       目标节点 ID
     * @param sourceHandle 源分支句柄（条件分支节点使用）
     * @param label        边显示标签
     */
    public record WorkflowEdge(
            String id,
            String source,
            String target,
            String sourceHandle,
            String label
    ) {}
}
