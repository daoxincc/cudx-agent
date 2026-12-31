package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.executor.ConditionNodeExecutor;
import com.cudx.cloud.workflow.engine.executor.StartNodeExecutor;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 覆盖 WF-28 ~ WF-32：引擎精确变量读取、条件节点空值/集合/尾零相等语义、字段名冲突防线及小数精度校验。
 */
class ConditionNodeExecutorAndPrecisionTest {

    private ObjectMapper objectMapper;
    private TemplateExpressionResolver resolver;
    private ConditionNodeExecutor conditionExecutor;
    private StartNodeExecutor startExecutor;
    private WorkflowGraphRoundTopologySupport topologySupport;
    private WorkflowFormService formService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        resolver = new TemplateExpressionResolver();
        conditionExecutor = new ConditionNodeExecutor(resolver);
        startExecutor = new StartNodeExecutor();
        topologySupport = new WorkflowGraphRoundTopologySupport(null, objectMapper);
        formService = new WorkflowFormService(objectMapper);
    }

    @Test
    void shouldPreserveDecimalPrecisionWhenReadingVariablesAndRoutingConditionsWf28() {
        Map<String, Object> lowVars = topologySupport.readVariables("{\"start\":{\"x\":99.999999999999999}}");
        Map<String, Object> eqVars = topologySupport.readVariables("{\"start\":{\"x\":100}}");
        Map<String, Object> highVars = topologySupport.readVariables("{\"start\":{\"x\":100.000000000000001}}");

        assertInstanceOf(BigDecimal.class, ((Map<?, ?>) lowVars.get("start")).get("x"));
        assertEquals(0, new BigDecimal("99.999999999999999").compareTo((BigDecimal) ((Map<?, ?>) lowVars.get("start")).get("x")));

        assertEquals("branch_lt", runCondition(lowVars, "start.x", "LT", "100").branchHandle());
        assertEquals("branch_default", runCondition(eqVars, "start.x", "LT", "100").branchHandle());
        assertEquals("branch_gt", runCondition(highVars, "start.x", "GT", "100").branchHandle());
        assertEquals("branch_default", runCondition(eqVars, "start.x", "GT", "100").branchHandle());
        assertEquals("branch_eq", runCondition(eqVars, "start.x", "EQ", "100").branchHandle());
    }

    @Test
    void shouldEvaluateEmptyCollectionsBlankStringsAndCollectionContainsAccuratelyWf29() {
        // 空集合 [] -> EMPTY 命中，NOT_EMPTY 不命中
        Map<String, Object> emptyListVars = Map.of("start", Map.of("tags", List.of()));
        assertEquals("branch_empty", runCondition(emptyListVars, "start.tags", "EMPTY", "").branchHandle());
        assertEquals("branch_default", runCondition(emptyListVars, "start.tags", "NOT_EMPTY", "").branchHandle());

        // 空字符串 / 空白字符串 -> 不得命中 LT 100
        Map<String, Object> blankVars = Map.of("start", Map.of("amount", ""));
        Map<String, Object> spacesVars = Map.of("start", Map.of("amount", "   "));
        assertEquals("branch_default", runCondition(blankVars, "start.amount", "LT", "100").branchHandle());
        assertEquals("branch_default", runCondition(spacesVars, "start.amount", "LT", "100").branchHandle());

        // 数值 0 非空且小于 100
        Map<String, Object> zeroVars = Map.of("start", Map.of("amount", BigDecimal.ZERO));
        assertEquals("branch_not_empty", runCondition(zeroVars, "start.amount", "NOT_EMPTY", "").branchHandle());
        assertEquals("branch_lt", runCondition(zeroVars, "start.amount", "LT", "100").branchHandle());

        // 多选集合按成员精确匹配，["AA"] 不得命中 CONTAINS "A"，["AA","A"] 命中；文本仍支持子串匹配
        Map<String, Object> similarCodeVars = Map.of("start", Map.of("tags", List.of("AA")));
        Map<String, Object> exactCodeVars = Map.of("start", Map.of("tags", List.of("AA", "A")));
        Map<String, Object> textVars = Map.of("start", Map.of("remark", "urgent approval needed"));
        assertEquals("branch_default", runCondition(similarCodeVars, "start.tags", "CONTAINS", "A").branchHandle());
        assertEquals("branch_contains", runCondition(exactCodeVars, "start.tags", "CONTAINS", "A").branchHandle());
        assertEquals("branch_contains", runCondition(textVars, "start.remark", "CONTAINS", "approval").branchHandle());
    }

    @Test
    void shouldCompareNumericEqualityIgnoringTrailingZerosWhileKeepingTextCodesExactWf30() {
        Map<String, Object> decimalZeroVars = topologySupport.readVariables("{\"start\":{\"amount\":10.0}}");
        Map<String, Object> expVars = topologySupport.readVariables("{\"start\":{\"amount\":1E+1}}");
        Map<String, Object> textCodeVars = Map.of("start", Map.of("code", "001"));

        assertEquals("branch_eq", runCondition(decimalZeroVars, "start.amount", "EQ", "10").branchHandle());
        assertEquals("branch_default", runCondition(decimalZeroVars, "start.amount", "NE", "10").branchHandle());
        assertEquals("branch_eq", runCondition(expVars, "start.amount", "EQ", "10").branchHandle());
        // 文本编号 "001" 与 "1" 不等价
        assertEquals("branch_default", runCondition(textCodeVars, "start.code", "EQ", "1").branchHandle());
    }

    @Test
    void shouldRejectReservedAndDottedFieldKeysOnPublishWhileKeepingLegacyResolutionWf31() {
        String reservedSchema = """
                {"version":2,"items":[{"field":"title","label":"标题","widget":"INPUT"}]}
                """;
        BusinessException reservedEx = assertThrows(BusinessException.class,
                () -> formService.validateFormSchemaForPublish(reservedSchema));
        assertEquals("workflow.definition.form_field_key_reserved", reservedEx.getMessageCode());

        String dottedSchema = """
                {"version":2,"items":[{"field":"cost.total","label":"总成本","widget":"NUMBER"}]}
                """;
        BusinessException dottedEx = assertThrows(BusinessException.class,
                () -> formService.validateFormSchemaForPublish(dottedSchema));
        assertEquals("workflow.definition.form_field_key_invalid", dottedEx.getMessageCode());

        // 存量实例兼容：start.cost.total 与 form.title 均可正确读取
        WfInstanceEntity instance = new WfInstanceEntity();
        instance.setId(UUID.randomUUID());
        instance.setStarterId("u-1");
        instance.setStarterName("张三");
        instance.setTitle("application");
        Map<String, Object> variables = new LinkedHashMap<>();
        Map<String, Object> startInput = new LinkedHashMap<>();
        startInput.put("title", "budget");
        startInput.put("cost.total", new BigDecimal("90"));
        variables.put("start", startInput);

        WorkflowGraph.WorkflowNode startNode = new WorkflowGraph.WorkflowNode("start", "START", "开始", Map.of(), Map.of());
        startExecutor.execute(new NodeExecutionContext(instance, null, startNode, null, variables));

        assertEquals("application", resolver.resolvePath("start.title", variables));
        assertEquals("budget", resolver.resolvePath("form.title", variables));
        assertEquals(0, new BigDecimal("90").compareTo((BigDecimal) resolver.resolvePath("start.cost.total", variables)));
        assertEquals(0, new BigDecimal("90").compareTo((BigDecimal) resolver.resolvePath("form.cost.total", variables)));
    }

    @Test
    void shouldEnforceConfiguredDecimalPrecisionOnInputWhilePreservingUneditedLegacyValuesWf32() {
        String precisionSchema = """
                {
                  "version": 2,
                  "items": [
                    { "field": "qty", "label": "数量", "widget": "NUMBER", "props": { "precision": 0 } },
                    { "field": "amount", "label": "金额", "widget": "NUMBER", "props": { "precision": 2 } },
                    { "field": "rate", "label": "汇率", "widget": "NUMBER", "props": { "precision": 6 } },
                    { "field": "rawNum", "label": "无限制数字", "widget": "NUMBER" }
                  ]
                }
                """;
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("approve_1", "APPROVAL", "审批", Map.of(),
                                Map.of("fieldPermissions", Map.of("amount", "EDIT", "qty", "EDIT")))
                ),
                List.of()
        );

        // 合法精度均通过（0 位、2 位、6 位、无限制）
        Map<String, Object> ok = formService.filterAndValidateForStart(
                precisionSchema, graph,
                Map.of("qty", "12", "amount", "12.34", "rate", "1.123456", "rawNum", "99.999999999999999")
        );
        assertEquals(0, new BigDecimal("12.34").compareTo((BigDecimal) ok.get("amount")));

        // 超出精度被拒绝
        BusinessException intEx = assertThrows(BusinessException.class,
                () -> formService.filterAndValidateForStart(precisionSchema, graph, Map.of("qty", "12.5")));
        assertEquals("workflow.form.field_integer_required", intEx.getMessageCode());

        BusinessException scaleEx = assertThrows(BusinessException.class,
                () -> formService.filterAndValidateForStart(precisionSchema, graph, Map.of("amount", "12.3456")));
        assertEquals("workflow.form.field_precision_exceeded", scaleEx.getMessageCode());

        // 审批场景：未编辑的存量超精度原值保留不阻断审批；主动编辑为超精度值则被拒绝
        Map<String, Object> legacyData = Map.of("amount", new BigDecimal("99.999999999999999"));
        WorkflowFormService.FormMergeResult unedited = formService.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        precisionSchema, graph, "approve_1", legacyData, null, true, null
                )
        );
        assertTrue(unedited.changes().isEmpty());
        assertEquals(0, new BigDecimal("99.999999999999999").compareTo((BigDecimal) unedited.mergedFormData().get("amount")));

        BusinessException editedOverScale = assertThrows(BusinessException.class,
                () -> formService.mergeAndValidateForApproval(
                        new WorkflowFormService.ApprovalFormMergeCommand(
                                precisionSchema, graph, "approve_1", legacyData,
                                Map.of("amount", "12.3456"), true, legacyData
                        )
                ));
        assertEquals("workflow.form.field_precision_exceeded", editedOverScale.getMessageCode());
    }

    @Test
    void conditionNode_shouldSafelySkipLegacyEmptyContainsAndEmptyExpression() {
        // WF-34: 存量已发布的空 CONTAINS 条件不得命中非空文本或集合
        NodeExecutionResult textContainsEmpty = runCondition(
                Map.of("start", Map.of("note", "other")), "start.note", "CONTAINS", ""
        );
        assertEquals("branch_default", textContainsEmpty.branchHandle());

        NodeExecutionResult listContainsEmpty = runCondition(
                Map.of("start", Map.of("tags", List.of("other"))), "start.tags", "CONTAINS", ""
        );
        assertEquals("branch_default", listContainsEmpty.branchHandle());

        // 存量空变量路径分支安全跳过，落入默认分支
        NodeExecutionResult emptyExpr = runCondition(
                Map.of("start", Map.of("amount", new BigDecimal("100"))), "   ", "GTE", "10"
        );
        assertEquals("branch_default", emptyExpr.branchHandle());
    }

    @Test
    void conditionNode_shouldUseConsistentUnicodeCaseComparisonWithOptionUniquenessWf39() {
        // 1. I 与 ı (U+0131)：发布校验允许共存，运行时提交 ı 不得命中 EQ I，必须命中 EQ ı
        String dotlessISchema = """
                {"version":2,"items":[
                  {"id":"f1","widget":"RADIO","field":"letter","label":"字母","options":[
                    {"label":"拉丁大写I","value":"I"},{"label":"无点小写i","value":"\u0131"}
                  ]}
                ]}
                """;
        formService.validateFormSchemaForPublish(dotlessISchema);
        Map<String, Object> dotlessIConfig = Map.of(
                "branches", List.of(
                        Map.of("id", "b_upper_i", "label", "命中I", "expression", "start.letter", "operator", "EQ", "value", "I"),
                        Map.of("id", "b_dotless_i", "label", "命中ı", "expression", "start.letter", "operator", "EQ", "value", "\u0131"),
                        Map.of("id", "b_default", "label", "默认", "isDefault", true)
                )
        );
        WorkflowGraph.WorkflowNode dotlessINode = new WorkflowGraph.WorkflowNode("cond_i", "CONDITION", "条件I", Map.of(), dotlessIConfig);
        assertEquals("b_dotless_i", conditionExecutor.execute(
                new NodeExecutionContext(new WfInstanceEntity(), null, dotlessINode, null,
                        Map.of("start", Map.of("letter", "\u0131")))).branchHandle());
        assertEquals("b_upper_i", conditionExecutor.execute(
                new NodeExecutionContext(new WfInstanceEntity(), null, dotlessINode, null,
                        Map.of("start", Map.of("letter", "I")))).branchHandle());

        // 2. 希腊字母 σ (U+03C3) 与 ς (U+03C2)：发布校验允许共存，运行时提交 ς 不得命中 EQ σ，必须命中 EQ ς
        String sigmaSchema = """
                {"version":2,"items":[
                  {"id":"f1","widget":"RADIO","field":"greek","label":"希腊字母","options":[
                    {"label":"普通sigma","value":"\u03c3"},{"label":"词尾sigma","value":"\u03c2"}
                  ]}
                ]}
                """;
        formService.validateFormSchemaForPublish(sigmaSchema);
        Map<String, Object> sigmaConfig = Map.of(
                "branches", List.of(
                        Map.of("id", "b_sigma", "label", "命中σ", "expression", "start.greek", "operator", "EQ", "value", "\u03c3"),
                        Map.of("id", "b_final_sigma", "label", "命中ς", "expression", "start.greek", "operator", "EQ", "value", "\u03c2"),
                        Map.of("id", "b_default", "label", "默认", "isDefault", true)
                )
        );
        WorkflowGraph.WorkflowNode sigmaNode = new WorkflowGraph.WorkflowNode("cond_s", "CONDITION", "条件Sigma", Map.of(), sigmaConfig);
        assertEquals("b_final_sigma", conditionExecutor.execute(
                new NodeExecutionContext(new WfInstanceEntity(), null, sigmaNode, null,
                        Map.of("start", Map.of("greek", "\u03c2")))).branchHandle());
        assertEquals("b_sigma", conditionExecutor.execute(
                new NodeExecutionContext(new WfInstanceEntity(), null, sigmaNode, null,
                        Map.of("start", Map.of("greek", "\u03c3")))).branchHandle());

        // 3. 普通 ASCII A 与 a：发布校验拒绝共存，运行时仍按统一忽略大小写匹配
        String asciiDupSchema = """
                {"version":2,"items":[
                  {"id":"f1","widget":"RADIO","field":"code","label":"编码","options":[
                    {"label":"大写A","value":"A"},{"label":"小写a","value":"a"}
                  ]}
                ]}
                """;
        BusinessException asciiDupEx = assertThrows(BusinessException.class,
                () -> formService.validateFormSchemaForPublish(asciiDupSchema));
        assertEquals("workflow.definition.form_option_value_duplicate", asciiDupEx.getMessageCode());
        assertEquals("branch_eq", runCondition(Map.of("start", Map.of("code", "a")), "start.code", "EQ", "A").branchHandle());
        assertEquals("branch_eq", runCondition(Map.of("start", Map.of("code", " A ")), "start.code", "EQ", "a").branchHandle());
    }

    private NodeExecutionResult runCondition(Map<String, Object> variables, String expr, String op, String val) {
        String branchId = "branch_" + op.toLowerCase();
        Map<String, Object> config = Map.of(
                "branches", List.of(
                        Map.of("id", branchId, "label", op, "expression", expr, "operator", op, "value", val, "isDefault", false),
                        Map.of("id", "branch_default", "label", "默认", "isDefault", true)
                )
        );
        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), config);
        return conditionExecutor.execute(new NodeExecutionContext(new WfInstanceEntity(), null, node, null, variables));
    }
}
