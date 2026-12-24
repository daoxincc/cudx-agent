package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.executor.ConditionNodeExecutor;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link TemplateExpressionResolver} 与 {@link ConditionNodeExecutor} 单元测试。
 */
class TemplateAndConditionExecutorTest {

    private final TemplateExpressionResolver resolver = new TemplateExpressionResolver();
    private final ConditionNodeExecutor executor = new ConditionNodeExecutor(resolver);

    @Test
    void templateResolver_rendersNestedPathsAndHandlesMissing() {
        Map<String, Object> vars = Map.of(
                "start", Map.of("amount", 5000, "dept", "研发部"),
                "ai_1", Map.of("riskLevel", "HIGH")
        );

        assertEquals("研发部 申请 5000 元，风险=HIGH，缺失=",
                resolver.render("{{start.dept}} 申请 {{ start.amount }} 元，风险={{ai_1.riskLevel}}，缺失={{missing.key}}", vars));
        assertEquals("", resolver.render(null, vars));
        assertEquals("plain", resolver.render("plain", Map.of()));
        assertEquals(5000, resolver.resolvePath("{{start.amount}}", vars));
        assertNull(resolver.resolvePath("start.amount.invalid", vars));
        assertNull(resolver.resolvePath(" ", vars));
    }

    @Test
    void conditionExecutor_evaluatesOperatorsDefaultBranchAndNoMatchError() {
        assertEquals(WorkflowNodeType.CONDITION, executor.supportedType());

        // 空分支配置直接透传继续
        NodeExecutionResult emptyRes = executor.execute(context(Map.of(), Map.of()));
        assertEquals("", emptyRes.output().get("matchedBranch"));

        // 命中数值 GT 分支
        List<Map<String, Object>> branches = List.of(
                Map.of("id", "b_high", "label", "大额", "expression", "start.amount", "operator", "GT", "value", "1000"),
                Map.of("id", "b_contains", "label", "紧急", "expression", "start.tag", "operator", "CONTAINS", "value", "urgent"),
                Map.of("id", "b_empty", "label", "空说明", "expression", "start.note", "operator", "EMPTY", "value", ""),
                Map.of("id", "b_default", "label", "默认", "isDefault", true)
        );
        NodeExecutionResult highRes = executor.execute(
                context(Map.of("branches", branches), Map.of("start", Map.of("amount", 5000))));
        assertEquals("b_high", highRes.branchHandle());

        // 命中 CONTAINS
        NodeExecutionResult containsRes = executor.execute(
                context(Map.of("branches", branches), Map.of("start", Map.of("amount", 100, "tag", "URGENT_TASK"))));
        assertEquals("b_contains", containsRes.branchHandle());

        // 命中 EMPTY
        NodeExecutionResult emptyNoteRes = executor.execute(
                context(Map.of("branches", branches), Map.of("start", Map.of("amount", 100, "tag", "normal"))));
        assertEquals("b_empty", emptyNoteRes.branchHandle());

        // 命中默认分支
        NodeExecutionResult defaultRes = executor.execute(
                context(Map.of("branches", branches), Map.of("start", Map.of("amount", 100, "tag", "normal", "note", "ok"))));
        assertEquals("b_default", defaultRes.branchHandle());

        // 无匹配且无默认分支抛异常
        List<Map<String, Object>> strictBranches = List.of(
                Map.of("id", "b1", "label", "相等", "expression", "start.code", "operator", "EQ", "value", "A"),
                Map.of("id", "b2", "label", "非空", "expression", "start.other", "operator", "NOT_EMPTY", "value", ""),
                Map.of("id", "b3", "label", "小于等于", "expression", "start.score", "operator", "LTE", "value", "10")
        );
        assertThrows(IllegalStateException.class, () -> executor.execute(
                context(Map.of("branches", strictBranches), Map.of("start", Map.of("code", "B", "score", 20)))));
    }

    private NodeExecutionContext context(Map<String, Object> config, Map<String, Object> vars) {
        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件网关", Map.of(), config);
        return new NodeExecutionContext(new WfInstanceEntity(), new WorkflowGraph(List.of(node), List.of()),
                node, new WfNodeExecutionEntity(), vars);
    }
}
