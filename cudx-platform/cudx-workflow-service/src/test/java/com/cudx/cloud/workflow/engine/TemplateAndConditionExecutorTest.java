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

        // WF-41 延伸：空分支配置或空白分支 ID 必须拒绝执行，绝不透传返回空句柄导致选中全部出边
        assertThrows(IllegalStateException.class, () -> executor.execute(context(Map.of(), Map.of())));
        assertThrows(IllegalStateException.class, () -> executor.execute(context(Map.of("branches", List.of()), Map.of())));
        assertThrows(IllegalStateException.class, () -> executor.execute(context(Map.of(
                "branches", List.of(
                        Map.of("id", "   ", "label", "空白ID", "expression", "start.code", "operator", "EQ", "value", "A"),
                        Map.of("id", "b_default", "label", "默认", "isDefault", true)
                )
        ), Map.of("start", Map.of("code", "A")))));

        // WF-44：未知运算符（如 GTEQ）必须拒绝执行，绝不当成相等比较；历史符号别名与未填写默认 EQ 正常保留
        assertThrows(IllegalStateException.class, () -> executor.execute(context(Map.of(
                "branches", List.of(
                        Map.of("id", "b_bad", "label", "错误运算符", "expression", "start.amount", "operator", "GTEQ", "value", "15000"),
                        Map.of("id", "b_default", "label", "默认", "isDefault", true)
                )
        ), Map.of("start", Map.of("amount", 15000)))));

        List<Map<String, Object>> aliasBranches = List.of(
                Map.of("id", "b_gte", "label", "大额别名", "expression", "start.amount", "operator", ">=", "value", "10000"),
                Map.of("id", "b_eq_alias", "label", "相等别名", "expression", "start.code", "operator", "==", "value", "OK"),
                Map.of("id", "b_eq_blank", "label", "默认相等", "expression", "start.flag", "operator", "", "value", "Y"),
                Map.of("id", "b_ne_alias", "label", "不等别名", "expression", "start.level", "operator", "!=", "value", "LOW"),
                Map.of("id", "b_default", "label", "默认", "isDefault", true)
        );
        assertEquals("b_gte", executor.execute(
                context(Map.of("branches", aliasBranches), Map.of("start", Map.of("amount", 15000)))).branchHandle());
        assertEquals("b_eq_alias", executor.execute(
                context(Map.of("branches", aliasBranches), Map.of("start", Map.of("amount", 500, "code", "OK")))).branchHandle());
        assertEquals("b_eq_blank", executor.execute(
                context(Map.of("branches", aliasBranches), Map.of("start", Map.of("amount", 500, "code", "NO", "flag", "Y")))).branchHandle());
        assertEquals("b_ne_alias", executor.execute(
                context(Map.of("branches", aliasBranches), Map.of("start", Map.of("amount", 500, "code", "NO", "flag", "N", "level", "HIGH")))).branchHandle());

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
