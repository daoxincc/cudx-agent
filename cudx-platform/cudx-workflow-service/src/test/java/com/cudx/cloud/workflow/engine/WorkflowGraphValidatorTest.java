package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph.WorkflowEdge;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph.WorkflowNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 工作流发布与新实例发起共用的画布校验回归测试。 */
class WorkflowGraphValidatorTest {

    private static final WorkflowNode START = new WorkflowNode("s", "START", "开始", Map.of(), Map.of());
    private static final WorkflowNode END = new WorkflowNode("e", "END", "结束", Map.of(), Map.of());
    private static final WorkflowNode CONDITION = new WorkflowNode("c", "CONDITION", "判断", Map.of(),
            Map.of("branches", List.of(Map.of("id", "yes", "expression", "start.x", "operator", "EMPTY"),
                    Map.of("id", "no", "isDefault", true))));

    /** 条件直连汇聚和经过审批的出口互斥，只有任一汇聚可以放行。 */
    @Test
    void checksDirectConditionInputToJoin() {
        for (String strategy : List.of("ALL", "ANY")) {
            WorkflowNode join = new WorkflowNode("j", "PARALLEL", "汇聚", Map.of(),
                    Map.of("mode", "JOIN", "joinStrategy", strategy));
            WorkflowNode approval = new WorkflowNode("a", "APPROVAL", "审批", Map.of(), Map.of());
            WorkflowGraph graph = new WorkflowGraph(List.of(START, CONDITION, approval, join, END), List.of(
                    new WorkflowEdge("1", "s", "c", null, ""),
                    new WorkflowEdge("2", "c", "j", "yes", ""),
                    new WorkflowEdge("3", "c", "a", "no", ""),
                    new WorkflowEdge("4", "a", "j", null, ""),
                    new WorkflowEdge("5", "j", "e", null, "")));
            if ("ALL".equals(strategy)) {
                reject(graph, "graph_join_mutually_exclusive_branches");
            } else {
                assertDoesNotThrow(() -> WorkflowGraphValidator.validateForPublish(graph));
            }
        }
    }

    /** 默认出口虽可到齐，但另一出口只命中直连边，依然无法完成全量汇聚。 */
    @Test
    void rejectsOnlyPartiallyCoveredJoin() {
        WorkflowNode join = new WorkflowNode("j", "PARALLEL", "汇聚", Map.of(),
                Map.of("mode", "JOIN", "joinStrategy", "ALL"));
        WorkflowNode approval = new WorkflowNode("a", "APPROVAL", "审批", Map.of(), Map.of());
        reject(new WorkflowGraph(List.of(START, CONDITION, approval, join, END), List.of(
                new WorkflowEdge("1", "s", "c", null, ""),
                new WorkflowEdge("2", "c", "j", "yes", ""),
                new WorkflowEdge("3", "c", "a", "no", ""),
                new WorkflowEdge("4", "a", "j", null, ""),
                new WorkflowEdge("5", "j", "e", null, ""),
                new WorkflowEdge("6", "c", "j", "no", ""))), "graph_join_mutually_exclusive_branches");
    }

    /** 并行兄弟路径到达全量汇聚时，条件出口不能绕开所需的审批直接结束。 */
    @Test
    void rejectsMissingInputWhenParallelSiblingReachesJoin() {
        WorkflowNode fork = new WorkflowNode("f", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK"));
        WorkflowNode join = new WorkflowNode("j", "PARALLEL", "汇聚", Map.of(), Map.of("mode", "JOIN"));
        WorkflowNode approval = new WorkflowNode("a", "APPROVAL", "审批", Map.of(), Map.of());
        WorkflowNode other = new WorkflowNode("other", "END", "其他", Map.of(), Map.of());
        reject(new WorkflowGraph(List.of(START, fork, CONDITION, approval, join, END, other), List.of(
                new WorkflowEdge("1", "s", "f", null, ""),
                new WorkflowEdge("2", "f", "c", null, ""),
                new WorkflowEdge("3", "c", "a", "yes", ""),
                new WorkflowEdge("4", "a", "j", null, ""),
                new WorkflowEdge("5", "j", "e", null, ""),
                new WorkflowEdge("6", "f", "j", null, ""),
                new WorkflowEdge("7", "c", "other", "no", ""))), "graph_join_mutually_exclusive_branches");
    }

    /** 退回后只会从目标重新推进，任一汇聚允许分支内退回，全量汇聚必须先重走分叉。 */
    @Test
    void filtersReturnTargetsByJoinStrategy() {
        WorkflowNode head = new WorkflowNode("h", "APPROVAL", "上游", Map.of(), Map.of());
        WorkflowNode fork = new WorkflowNode("f", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK"));
        WorkflowNode a = new WorkflowNode("a", "APPROVAL", "分支甲", Map.of(), Map.of());
        WorkflowNode b = new WorkflowNode("b", "APPROVAL", "分支乙", Map.of(), Map.of());
        WorkflowNode next = new WorkflowNode("n", "APPROVAL", "复核", Map.of(),
                Map.of("rejectStrategy", "SPECIFIC", "rejectTargetNodeId", "a"));
        for (String strategy : List.of("ALL", "ANY")) {
            WorkflowNode join = new WorkflowNode("j", "PARALLEL", "汇聚", Map.of(),
                    Map.of("mode", "JOIN", "joinStrategy", strategy));
            WorkflowGraph graph = new WorkflowGraph(List.of(START, head, fork, a, b, join, next, END), List.of(
                    new WorkflowEdge("1", "s", "h", null, ""), new WorkflowEdge("2", "h", "f", null, ""),
                    new WorkflowEdge("3", "f", "a", null, ""), new WorkflowEdge("4", "f", "b", null, ""),
                    new WorkflowEdge("5", "a", "j", null, ""), new WorkflowEdge("6", "b", "j", null, ""),
                    new WorkflowEdge("7", "j", "n", null, ""), new WorkflowEdge("8", "n", "e", null, "")));
            assertEquals(Set.of("s", "h"), WorkflowGraphValidator.returnTargetIds(graph, "b"));
            if ("ALL".equals(strategy)) {
                assertEquals(Set.of("s", "h"), WorkflowGraphValidator.returnTargetIds(graph, "n"));
                assertEquals("workflow.task.return_target_not_allowed", assertThrows(BusinessException.class,
                        () -> WorkflowGraphValidator.validateForPublish(graph)).getMessageCode());
            } else {
                assertEquals(Set.of("s", "h", "a", "b"), WorkflowGraphValidator.returnTargetIds(graph, "n"));
                assertDoesNotThrow(() -> WorkflowGraphValidator.validateForPublish(graph));
            }
        }
    }

    /** 旧连线无法命中，不能纳入可达拓扑。 */
    @Test
    void rejectsDeletedBranchHandle() {
        WorkflowNode other = new WorkflowNode("other", "END", "其他", Map.of(), Map.of());
        reject(new WorkflowGraph(List.of(START, CONDITION, END, other), List.of(
                new WorkflowEdge("1", "s", "c", null, ""),
                new WorkflowEdge("2", "c", "e", "yes", ""),
                new WorkflowEdge("3", "c", "e", "no", ""),
                new WorkflowEdge("4", "c", "other", "deleted", ""))), "graph_invalid_edge");
    }

    /** 运行时不支持的类型和重复起点不可发布。 */
    @Test
    void rejectsInvalidNodeTypesAndDuplicateStarts() {
        reject(linear("UNKNOWN", Map.of()), "graph_invalid_node");
        reject(linear(" CONDITION ", Map.of()), "graph_invalid_node");
        reject(linear("START", Map.of()), "graph_multiple_starts");
    }

    /** 未指定策略保留默认行为，未知值不能悄悄切换为或签、分叉等默认策略。 */
    @Test
    void rejectsUnknownExplicitStrategies() {
        for (String key : List.of("approvalMode", "rejectStrategy", "timeoutAction")) {
            reject(linear("APPROVAL", Map.of(key, "UNKNOWN")), "graph_invalid_strategy");
        }
        reject(linear("PARALLEL", Map.of("mode", "UNKNOWN")), "graph_invalid_strategy");
        reject(linear("PARALLEL", Map.of("mode", "JOIN", "joinStrategy", "UNKNOWN")), "graph_invalid_strategy");
        assertDoesNotThrow(() -> WorkflowGraphValidator.validateForPublish(linear("APPROVAL", Map.of())));
    }

    /** 小数、溢出和越界比例不能在运行时静默改变设置。 */
    @Test
    void validatesApprovalNumbers() {
        for (String key : List.of("timeoutHours", "remindHours")) {
            for (Object raw : List.of(1.5, -1, "2147483648", "abc")) {
                reject(linear("APPROVAL", Map.of(key, raw)), "graph_approval_hours");
            }
        }
        for (Object raw : List.of(0, 60.5, 101)) {
            reject(linear("APPROVAL", Map.of("approvalMode", "ALL", "passRatio", raw)), "graph_approval_ratio");
        }
        assertDoesNotThrow(() -> WorkflowGraphValidator.validateForPublish(linear("APPROVAL",
                Map.of("approvalMode", "ALL", "passRatio", "60.0", "timeoutHours", 24.0, "remindHours", 0))));
    }

    /**
     * 创建包含一个中间节点的流程。
     *
     * @param type 中间节点类型
     * @param config 节点配置
     * @return 流程图
     */
    private WorkflowGraph linear(String type, Map<String, Object> config) {
        return new WorkflowGraph(List.of(START, new WorkflowNode("n", type, "节点", Map.of(), config), END),
                List.of(new WorkflowEdge("1", "s", "n", null, ""), new WorkflowEdge("2", "n", "e", null, "")));
    }

    /**
     * 校验拒绝原因。
     *
     * @param graph 流程图
     * @param reason 预期原因
     */
    private void reject(WorkflowGraph graph, String reason) {
        assertEquals("workflow.definition." + reason, assertThrows(BusinessException.class,
                () -> WorkflowGraphValidator.validateForPublish(graph)).getMessageCode());
    }
}
