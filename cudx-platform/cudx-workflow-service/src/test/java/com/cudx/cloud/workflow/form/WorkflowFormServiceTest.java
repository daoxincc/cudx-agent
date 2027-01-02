package com.cudx.cloud.workflow.form;

import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.WorkflowGraphValidator;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.support.ExactNumberMapDeserializer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WorkflowFormService} 自定义表单解析、权限控制、服务端校验与脱敏单元测试。
 */
class WorkflowFormServiceTest {

    private final WorkflowFormService service = new WorkflowFormService(new ObjectMapper());

    /** 精度约束下必须存在至少一个可填写的值，允许端点取值、跨零和未设置精度。 */
    @Test
    void checksRepresentableValuesInClosedRange() {
        String schema = """
                {"version":2,"items":[{"widget":"NUMBER","field":"x","props":{"precision":%s},
                  "rules":{"required":true,"min":%s,"max":%s}}]}
                """;
        for (String invalid : List.of(schema.formatted(2, "1.001", "1.009"),
                schema.formatted(2, "-1.009", "-1.001"), schema.formatted(0, "0.1", "0.9"),
                schema.formatted(2, "1.001", "1.001"), schema.formatted(2, "99.999999999999998", "99.999999999999999"))) {
            assertEquals("workflow.definition.form_range_precision_conflict", assertThrows(BusinessException.class,
                    () -> service.validateFormSchemaForPublish(invalid)).getMessageCode());
        }
        for (String valid : List.of(schema.formatted(2, "1.001", "1.01"),
                schema.formatted(2, "-1.009", "-1.00"), schema.formatted(0, "-0.1", "0.1"),
                schema.formatted(2, "1.009", "1.011"), schema.formatted("null", "1.001", "1.009"))) {
            assertDoesNotThrow(() -> service.validateFormSchemaForPublish(valid));
        }
    }

    /** 发布时拦截不可执行的规则，同时保留精确边界与旧版空数组。 */
    @Test
    void validatesRuleSyntaxAndBoundsBeforePublish() {
        String schema = """
                {"version":2,"items":[{"widget":"%s","field":"x","rules":{%s}}]}
                """;
        String invalidPattern = schema.formatted("INPUT", "\"pattern\":\"[\"");
        assertEquals("workflow.definition.form_pattern_invalid", assertThrows(BusinessException.class,
                () -> service.validateFormSchemaForPublish(invalidPattern)).getMessageCode());
        for (String invalid : List.of(
                schema.formatted("NUMBER", "\"min\":5,\"max\":3"),
                schema.formatted("NUMBER", "\"min\":100,\"max\":99.999999999999999"),
                schema.formatted("TEXTAREA", "\"minLength\":6,\"maxLength\":2"))) {
            assertEquals("workflow.definition.form_range_invalid", assertThrows(BusinessException.class,
                    () -> service.validateFormSchemaForPublish(invalid)).getMessageCode());
        }
        assertDoesNotThrow(() -> service.validateFormSchemaForPublish(schema.formatted("NUMBER", "\"min\":0,\"max\":0")));
        assertDoesNotThrow(() -> service.validateFormSchemaForPublish(schema.formatted("NUMBER", "\"max\":-1")));
        assertDoesNotThrow(() -> service.validateFormSchemaForPublish("[]"));
        assertEquals("workflow.definition.form_schema_invalid", assertThrows(BusinessException.class,
                () -> service.validateFormSchemaForPublish("{\"items\":false}")).getMessageCode());
        String digits = schema.formatted("INPUT", "\"pattern\":\"[0-9]+\"");
        assertDoesNotThrow(() -> service.validateFormSchemaForPublish(digits));
        assertEquals("workflow.form.field_pattern_invalid", assertThrows(BusinessException.class,
                () -> service.filterAndValidateForStart(digits, null, Map.of("x", "abc123"))).getMessageCode());
    }

    /** 条件路径不能包含空段或段首尾空格，模板外层留白不影响合法字段。 */
    @Test
    void checksConditionPathSegments() {
        for (String path : List.of("start. total", "form .x", "form.x..id", "start.x.", "{{ }}", "{{start.x",
                "start.x}}", "{{{{start.x}}}}", "ai_1..risk", "{{ ai_1.risk }}", "{{ start.total }}")) {
            WorkflowGraph graph = new WorkflowGraph(List.of(
                    new WorkflowGraph.WorkflowNode("s", "START", "开始", Map.of(), Map.of()),
                    new WorkflowGraph.WorkflowNode("c", "CONDITION", "判断", Map.of(), Map.of("branches", List.of(
                            Map.of("id", "a", "operator", "NOT_EMPTY", "expression", path),
                            Map.of("id", "b", "isDefault", true)))),
                    new WorkflowGraph.WorkflowNode("yes", "END", "命中", Map.of(), Map.of()),
                    new WorkflowGraph.WorkflowNode("no", "END", "默认", Map.of(), Map.of())), List.of(
                    new WorkflowGraph.WorkflowEdge("1", "s", "c", null, ""),
                    new WorkflowGraph.WorkflowEdge("2", "c", "yes", "a", ""),
                    new WorkflowGraph.WorkflowEdge("3", "c", "no", "b", "")));
            if (path.equals("{{ start.total }}") || path.equals("{{ ai_1.risk }}")) {
                assertDoesNotThrow(() -> WorkflowGraphValidator.validateForPublish(graph));
            } else {
                assertEquals("workflow.definition.condition_path_invalid", assertThrows(BusinessException.class,
                        () -> WorkflowGraphValidator.validateForPublish(graph)).getMessageCode());
            }
        }
    }

    private static final String V2_SCHEMA = """
            {
              "version": 2,
              "items": [
                {
                  "widget": "GRID",
                  "cols": [
                    {
                      "children": [
                        {"field": "title", "label": "标题", "widget": "INPUT", "rules": {"required": true, "minLength": 2, "maxLength": 20}},
                        {"field": "amount", "label": "金额", "widget": "NUMBER", "rules": {"min": 1, "max": 10000}}
                      ]
                    },
                    {
                      "children": [
                        {"field": "email", "label": "邮箱", "widget": "INPUT", "rules": {"pattern": "^[^@]+@[^@]+$", "patternMessage": "邮箱格式错误"}},
                        {"field": "secretNote", "label": "内部备注", "widget": "TEXTAREA"}
                      ]
                    }
                  ]
                },
                {
                  "widget": "SECTION",
                  "children": [
                    {"field": "comment", "label": "审批意见", "widget": "TEXTAREA"}
                  ]
                }
              ]
            }
            """;

    private static final String V1_SCHEMA = """
            [
              {"field": "summary", "label": "申请说明", "type": "textarea", "required": true}
            ]
            """;

    @Test
    void extractFieldDefs_supportsV1V2AndHandlesInvalidJson() {
        List<FormFieldDef> v2 = service.extractFieldDefs(V2_SCHEMA);
        assertEquals(5, v2.size());
        assertEquals("title", v2.get(0).field());
        assertEquals("comment", v2.get(4).field());

        List<FormFieldDef> v1 = service.extractFieldDefs(V1_SCHEMA);
        assertEquals(1, v1.size());
        assertEquals("summary", v1.get(0).field());

        assertTrue(service.extractFieldDefs("").isEmpty());
        assertTrue(service.extractFieldDefs("{bad-json").isEmpty());
    }

    @Test
    void filterAndValidateForStart_enforcesPermissionsAndValidationRules() {
        WorkflowGraph graph = sampleGraph();
        Map<String, String> startPerms = service.resolveStartPermissionNames(V2_SCHEMA, graph);
        assertEquals("HIDDEN", startPerms.get("secretNote"));

        // 正常提交：隐藏字段会被白名单过滤
        Map<String, Object> sanitized = service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of(
                "title", "差旅报销",
                "amount", 500,
                "email", "alice@cudx.io",
                "secretNote", "should-be-stripped"
        ));
        assertEquals("差旅报销", sanitized.get("title"));
        assertFalse(sanitized.containsKey("secretNote"));

        // 必填校验
        assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("amount", 10)));
        // 数字范围校验
        assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "报销", "amount", 0)));
        assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "报销", "amount", 20000)));
        assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "报销", "amount", "NaN-text")));
        // 长度与正则校验
        assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "A")));
        assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "a".repeat(25))));
        assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "报销", "email", "bad-email")));
    }

    @Test
    void mergeAndValidateForApproval_tracksChangesAndMasksHiddenFields() {
        WorkflowGraph graph = sampleGraph();
        Map<String, Object> current = Map.of("title", "采购申请", "amount", 100, "secretNote", "机密");

        WorkflowFormService.FormMergeResult result = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        V2_SCHEMA, graph, "approve_1", current,
                        Map.of("title", "恶意篡改只读字段", "amount", 200, "comment", "同意采购"),
                        true
                )
        );
        // title 在审批节点为只读，不得被修改；amount 与 comment 可编辑且产生变更留痕
        assertEquals("采购申请", result.mergedFormData().get("title"));
        assertEquals(0, new BigDecimal("200").compareTo((BigDecimal) result.mergedFormData().get("amount")));
        assertEquals("同意采购", result.mergedFormData().get("comment"));
        assertEquals(2, result.changes().size());

        // 脱敏：移除 HIDDEN 字段
        Map<String, String> perms = service.resolvePermissionNames(V2_SCHEMA, graph, "approve_1", FieldPermission.READONLY);
        Map<String, Object> masked = service.maskHiddenFields(result.mergedFormData(), perms);
        assertFalse(masked.containsKey("secretNote"));
        assertTrue(masked.containsKey("title"));
    }

    @Test
    void numericFields_rejectNonFiniteValuesAndNormalizeStorageType() {
        WorkflowGraph graph = sampleGraph();

        // 发起场景：拒绝字符串 NaN / Infinity / -Infinity / 溢出，以及非有限 Double
        for (Object invalid : List.of("NaN", "Infinity", "-Infinity", "1e309", Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "报销", "amount", invalid)));
            assertEquals(WorkflowErrorCode.FORM_FIELD_NUMBER_INVALID.messageCode(), ex.getMessageCode());
        }

        // 发起场景：合法上下界及数字字符串规范化为数值对象
        Map<String, Object> minBound = service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "报销", "amount", "1"));
        assertInstanceOf(BigDecimal.class, minBound.get("amount"));
        assertEquals(0, new BigDecimal("1").compareTo((BigDecimal) minBound.get("amount")));

        Map<String, Object> maxBound = service.filterAndValidateForStart(V2_SCHEMA, graph, Map.of("title", "报销", "amount", "10000"));
        assertInstanceOf(BigDecimal.class, maxBound.get("amount"));

        // 审批合并场景：同样拒绝非有限值与越界值，并规范化合法数字字符串
        Map<String, Object> current = Map.of("title", "报销", "amount", 100);
        for (Object invalid : List.of("NaN", "Infinity", "1e309", Double.NaN)) {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.mergeAndValidateForApproval(
                    new WorkflowFormService.ApprovalFormMergeCommand(
                            V2_SCHEMA, graph, "approve_1", current,
                            Map.of("amount", invalid, "comment", "ok"), true)));
            assertEquals(WorkflowErrorCode.FORM_FIELD_NUMBER_INVALID.messageCode(), ex.getMessageCode());
        }
        BusinessException outOfRange = assertThrows(BusinessException.class, () -> service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        V2_SCHEMA, graph, "approve_1", current,
                        Map.of("amount", "10001", "comment", "ok"), true)));
        assertEquals(WorkflowErrorCode.FORM_FIELD_MAX_VALUE.messageCode(), outOfRange.getMessageCode());

        WorkflowFormService.FormMergeResult merged = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        V2_SCHEMA, graph, "approve_1", current,
                        Map.of("amount", "250.5", "comment", "同意"), true));
        assertInstanceOf(BigDecimal.class, merged.mergedFormData().get("amount"));
        assertEquals(0, new BigDecimal("250.5").compareTo((BigDecimal) merged.mergedFormData().get("amount")));
    }

    @Test
    void validateAutoApproveRequiredFields_blocksConflictAndAllowsSafeConfigurations() {
        WorkflowGraph.WorkflowNode start = new WorkflowGraph.WorkflowNode(
                "start_1", "START", "开始", Map.of(),
                Map.of("fieldPermissions", Map.of("comment", "HIDDEN"))
        );
        WorkflowGraph.WorkflowNode conflictingApprove = new WorkflowGraph.WorkflowNode(
                "approve_1", "APPROVAL", "部门审批", Map.of(),
                Map.of(
                        "timeoutHours", 24,
                        "timeoutAction", "AUTO_APPROVE",
                        "fieldPermissions", Map.of("comment", "REQUIRED")
                )
        );
        WorkflowGraph conflictingGraph = new WorkflowGraph(List.of(start, conflictingApprove), List.of());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.validateAutoApproveRequiredFields(conflictingGraph, V2_SCHEMA));
        assertEquals(WorkflowErrorCode.DEFINITION_APPROVAL_AUTO_APPROVE_REQUIRED_FIELD_CONFLICT.messageCode(), ex.getMessageCode());

        // 发起时已强制填写的字段（title 在 schema 中 required=true 且开始节点可写）允许配置 AUTO_APPROVE
        WorkflowGraph.WorkflowNode safeApprove = new WorkflowGraph.WorkflowNode(
                "approve_2", "APPROVAL", "复核审批", Map.of(),
                Map.of(
                        "timeoutHours", 24,
                        "timeoutAction", "AUTO_APPROVE",
                        "fieldPermissions", Map.of("title", "REQUIRED", "comment", "EDIT")
                )
        );
        assertDoesNotThrow(() -> service.validateAutoApproveRequiredFields(
                new WorkflowGraph(List.of(start, safeApprove), List.of()), V2_SCHEMA));
    }

    @Test
    void shouldValidateAndCompareNumbersWithDecimalPrecision() {
        String schema = """
                {
                  "version": 2,
                  "items": [
                    { "field": "amount", "label": "金额", "widget": "NUMBER", "rules": { "min": 1, "max": 100 } },
                    { "field": "readonlyAmt", "label": "锁定金额", "widget": "NUMBER" }
                  ]
                }
                """;
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode(
                                "approve_1", "APPROVAL", "审批", Map.of(),
                                Map.of("fieldPermissions", Map.of("amount", "EDIT", "readonlyAmt", "READONLY"))
                        )
                ),
                List.of()
        );

        // 等于上限与等于下限均应通过
        Map<String, Object> atMax = service.filterAndValidateForStart(schema, graph, Map.of("amount", "100"));
        assertEquals(0, new java.math.BigDecimal("100").compareTo((java.math.BigDecimal) atMax.get("amount")));
        Map<String, Object> atMin = service.filterAndValidateForStart(schema, graph, Map.of("amount", "1"));
        assertEquals(0, new java.math.BigDecimal("1").compareTo((java.math.BigDecimal) atMin.get("amount")));

        // 略超上限与略低于下限（double 精度下会被舍入到边界）必须被精确拒绝
        BusinessException overMax = assertThrows(BusinessException.class,
                () -> service.filterAndValidateForStart(schema, graph, Map.of("amount", "100.000000000000001")));
        assertEquals("workflow.form.field_max_value", overMax.getMessageCode());

        BusinessException underMin = assertThrows(BusinessException.class,
                () -> service.filterAndValidateForStart(schema, graph, Map.of("amount", "0.9999999999999999")));
        assertEquals("workflow.form.field_min_value", underMin.getMessageCode());

        // 超大指数字符串仍应被有限量级护栏拒绝
        BusinessException hugeExp = assertThrows(BusinessException.class,
                () -> service.filterAndValidateForStart(schema, graph, Map.of("amount", "1e10000000")));
        assertEquals("workflow.form.field_number_invalid", hugeExp.getMessageCode());

        // 审批阶段仅末位发生微小变化必须被识别为实际变更（不因 double 舍入漏判），只读字段不得被篡改
        WorkflowFormService.FormMergeResult mergeRes = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        schema, graph, "approve_1",
                        Map.of("amount", new BigDecimal("50"), "readonlyAmt", new BigDecimal("100")),
                        Map.of("amount", "50.000000000000001", "readonlyAmt", "100.000000000000001"),
                        true
                )
        );
        assertEquals(1, mergeRes.changes().size());
        assertEquals("amount", mergeRes.changes().getFirst().field());
        assertEquals(0, new BigDecimal("50.000000000000001").compareTo((BigDecimal) mergeRes.mergedFormData().get("amount")));
        assertEquals(0, new BigDecimal("100").compareTo((BigDecimal) mergeRes.mergedFormData().get("readonlyAmt")));

        // WF-10 全链路验证：默认 ObjectMapper 反序列化 JSON 数字 -> 发起校验 -> 序列化落库 -> 详情读回 -> 再次审批
        ObjectMapper defaultMapper = new ObjectMapper();
        String overMaxReqJson = """
                {"definitionId":"00000000-0000-0000-0000-000000000001","formData":{"amount":100.000000000000001}}
                """;
        com.cudx.cloud.workflow.dto.StartInstanceRequest overMaxReq =
                defaultMapper.readValue(overMaxReqJson, com.cudx.cloud.workflow.dto.StartInstanceRequest.class);
        assertInstanceOf(BigDecimal.class, overMaxReq.formData().get("amount"));
        BusinessException jsonOverMax = assertThrows(BusinessException.class,
                () -> service.filterAndValidateForStart(schema, graph, overMaxReq.formData()));
        assertEquals("workflow.form.field_max_value", jsonOverMax.getMessageCode());

        String validReqJson = """
                {"definitionId":"00000000-0000-0000-0000-000000000001","formData":{"amount":99.999999999999999}}
                """;
        com.cudx.cloud.workflow.dto.StartInstanceRequest validReq =
                defaultMapper.readValue(validReqJson, com.cudx.cloud.workflow.dto.StartInstanceRequest.class);
        Map<String, Object> saved = service.filterAndValidateForStart(schema, graph, validReq.formData());
        String persistedJson = defaultMapper.writeValueAsString(saved);
        Map<String, Object> reloaded = ExactNumberMapDeserializer.readExactMap(defaultMapper, persistedJson);
        assertInstanceOf(BigDecimal.class, reloaded.get("amount"));
        assertEquals(0, new BigDecimal("99.999999999999999").compareTo((BigDecimal) reloaded.get("amount")));

        String handleReqJson = """
                {"action":"APPROVE","comment":"微调","formData":{"amount":99.999999999999998}}
                """;
        com.cudx.cloud.workflow.dto.HandleTaskRequest handleReq =
                defaultMapper.readValue(handleReqJson, com.cudx.cloud.workflow.dto.HandleTaskRequest.class);
        WorkflowFormService.FormMergeResult afterReloadMerge = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        schema, graph, "approve_1", reloaded, handleReq.formData(), true
                )
        );
        assertEquals(1, afterReloadMerge.changes().size());
        assertEquals(0, new BigDecimal("99.999999999999998").compareTo((BigDecimal) afterReloadMerge.mergedFormData().get("amount")));
    }

    @Test
    void shouldDetectConcurrentFieldConflictPreserveHighPrecisionRulesAndFilterExplicitEmptyV2Form() {
        // WF-18：表单规则中的 JSON 数字小数上限（99.999999999999999）不得在解析 Schema 树时被舍入为 100.0
        String precisionRuleSchema = """
                {
                  "version": 2,
                  "items": [
                    { "field": "amount", "label": "金额", "widget": "NUMBER", "rules": { "min": "0.000000000000001", "max": 99.999999999999999 } },
                    { "field": "remark", "label": "备注", "widget": "INPUT" }
                  ]
                }
                """;
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode(
                                "approve_1", "APPROVAL", "会签审批", Map.of(),
                                Map.of("fieldPermissions", Map.of("amount", "EDIT", "remark", "EDIT"))
                        )
                ),
                List.of()
        );
        // 等于规则上限通过，超过最小单位（100）必须被拒绝
        Map<String, Object> exactBoundary = service.filterAndValidateForStart(
                precisionRuleSchema, graph, Map.of("amount", "99.999999999999999"));
        assertEquals(0, new BigDecimal("99.999999999999999").compareTo((BigDecimal) exactBoundary.get("amount")));
        BusinessException overRuleMax = assertThrows(BusinessException.class,
                () -> service.filterAndValidateForStart(precisionRuleSchema, graph, Map.of("amount", "100")));
        assertEquals("workflow.form.field_max_value", overRuleMax.getMessageCode());

        // WF-16：会签并发场景（A 已将金额从 80 改为 90）
        Map<String, Object> latestAfterA = Map.of("amount", new BigDecimal("90"), "remark", "初始备注");
        // 1. B 未修改任何字段直接同意 -> 保留 90，无变更
        WorkflowFormService.FormMergeResult bNoEdit = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        precisionRuleSchema, graph, "approve_1", latestAfterA, null, true, null));
        assertEquals(0, new BigDecimal("90").compareTo((BigDecimal) bNoEdit.mergedFormData().get("amount")));
        assertTrue(bNoEdit.changes().isEmpty());

        // 2. B 只修改备注 -> 保留 A 的 90，仅记录备注变更
        WorkflowFormService.FormMergeResult bEditRemark = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        precisionRuleSchema, graph, "approve_1", latestAfterA,
                        Map.of("remark", "B补充说明"), true, Map.of("remark", "初始备注")));
        assertEquals(0, new BigDecimal("90").compareTo((BigDecimal) bEditRemark.mergedFormData().get("amount")));
        assertEquals("B补充说明", bEditRemark.mergedFormData().get("remark"));
        assertEquals(1, bEditRemark.changes().size());

        // 3. B 也修改金额为 85，但基线仍是旧值 80 -> 抛出 409 字段并发冲突，绝不覆盖 A 的 90
        BusinessException conflictEx = assertThrows(BusinessException.class, () -> service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        precisionRuleSchema, graph, "approve_1", latestAfterA,
                        Map.of("amount", new BigDecimal("85")), true, Map.of("amount", new BigDecimal("80")))));
        assertEquals(409, conflictEx.getCode());
        assertEquals("workflow.form.field_concurrent_conflict", conflictEx.getMessageCode());

        // WF-20：显式 V2 空表单应丢弃残留旧字段；未配置表单的 "[]" 仍保留自定义参数透传
        Map<String, Object> emptyV2Filtered = service.filterAndValidateForStart(
                "{\"version\":2,\"items\":[]}", graph, Map.of("reason", "旧版事由"));
        assertTrue(emptyV2Filtered.isEmpty());
        Map<String, Object> unconfiguredPassThrough = service.filterAndValidateForStart(
                "[]", graph, Map.of("customParam", "v1"));
        assertEquals("v1", unconfiguredPassThrough.get("customParam"));
    }

    @Test
    void shouldAllowFirstTimeSwitchWithNullBaseAndValidateStaticOptions() {
        // WF-21：发起节点隐藏 flag，审批节点首次打开开关时 baseFormData.flag 为 null 不应误报并发冲突
        String switchSchema = """
                {
                  "version": 2,
                  "items": [
                    { "field": "flag", "label": "加急标记", "widget": "SWITCH" }
                  ]
                }
                """;
        WorkflowGraph switchGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode(
                                "start_1", "START", "开始", Map.of(),
                                Map.of("fieldPermissions", Map.of("flag", "HIDDEN"))
                        ),
                        new WorkflowGraph.WorkflowNode(
                                "approve_1", "APPROVAL", "审批", Map.of(),
                                Map.of("fieldPermissions", Map.of("flag", "EDIT"))
                        )
                ),
                List.of()
        );
        Map<String, Object> startedForm = service.filterAndValidateForStart(switchSchema, switchGraph, Map.of("flag", true));
        assertTrue(startedForm.isEmpty());

        Map<String, Object> nullBase = new java.util.LinkedHashMap<>();
        nullBase.put("flag", null);
        // 1. 从未填写 -> 首次设为 true，base=null 正常通过
        WorkflowFormService.FormMergeResult firstFill = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        switchSchema, switchGraph, "approve_1", startedForm,
                        Map.of("flag", true), true, nullBase
                )
        );
        assertEquals(Boolean.TRUE, firstFill.mergedFormData().get("flag"));
        assertEquals(1, firstFill.changes().size());

        // 2. 已存 false -> 改为 true，base=false 正常通过
        WorkflowFormService.FormMergeResult fromFalse = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        switchSchema, switchGraph, "approve_1", Map.of("flag", false),
                        Map.of("flag", true), true, Map.of("flag", false)
                )
        );
        assertEquals(Boolean.TRUE, fromFalse.mergedFormData().get("flag"));

        // 3. 另一审批人已显式改为 false，当前审批人基线为 null 且想改为 true -> 仍应抛出 409 真实并发冲突
        BusinessException switchConflict = assertThrows(BusinessException.class, () -> service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        switchSchema, switchGraph, "approve_1", Map.of("flag", false),
                        Map.of("flag", true), true, nullBase
                )
        ));
        assertEquals(409, switchConflict.getCode());
        assertEquals("workflow.form.field_concurrent_conflict", switchConflict.getMessageCode());

        // WF-22：静态选项控件（SELECT / RADIO / CHECKBOX）拒绝已删除选项，仅改标签保留合法值，动态字典/人员控件不受静态选项限制
        String optionSchema = """
                {
                  "version": 2,
                  "items": [
                    {
                      "field": "choice",
                      "label": "下拉选项",
                      "widget": "SELECT",
                      "options": [{ "label": "新选项名称", "value": "NEW" }]
                    },
                    {
                      "field": "level",
                      "label": "单选级别",
                      "widget": "RADIO",
                      "options": [{ "label": "紧急（改名）", "value": "HIGH" }]
                    },
                    {
                      "field": "tags",
                      "label": "多选标签",
                      "widget": "CHECKBOX",
                      "options": [
                        { "label": "标签A", "value": "A" },
                        { "label": "标签B", "value": "B" }
                      ]
                    },
                    {
                      "field": "dictVal",
                      "label": "动态字典",
                      "widget": "DICT_SELECT",
                      "dictCode": "biz_type"
                    },
                    {
                      "field": "owner",
                      "label": "负责人",
                      "widget": "USER_SELECT"
                    }
                  ]
                }
                """;
        WorkflowGraph optionGraph = new WorkflowGraph(
                List.of(new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of())),
                List.of()
        );
        // 合法静态选项 + 仅改标签 + 动态字典/人员均通过
        Map<String, Object> validResult = service.filterAndValidateForStart(
                optionSchema, optionGraph,
                Map.of("choice", "NEW", "level", "HIGH", "tags", List.of("A", "B"), "dictVal", "ANY_DICT", "owner", "u-100")
        );
        assertEquals("NEW", validResult.get("choice"));
        assertEquals("HIGH", validResult.get("level"));
        assertEquals(List.of("A", "B"), validResult.get("tags"));

        // 已删除的单选下拉选项被拒绝
        BusinessException deletedSelect = assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(
                optionSchema, optionGraph, Map.of("choice", "OLD")
        ));
        assertEquals("workflow.form.field_option_invalid", deletedSelect.getMessageCode());

        // 多选包含部分失效选项被拒绝
        BusinessException partialInvalidMulti = assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(
                optionSchema, optionGraph, Map.of("tags", List.of("A", "DELETED"))
        ));
        assertEquals("workflow.form.field_option_invalid", partialInvalidMulti.getMessageCode());

        // WF-22 续：删除全部静态选项（options: []）时，单选/下拉/多选非空提交均被拒绝，且发布前校验拦截空选项
        String emptyOptionSchema = """
                {
                  "version": 2,
                  "items": [
                    { "field": "choice", "label": "下拉选项", "widget": "SELECT", "options": [] },
                    { "field": "level", "label": "单选级别", "widget": "RADIO", "options": [] },
                    { "field": "tags", "label": "多选标签", "widget": "CHECKBOX", "options": [] }
                  ]
                }
                """;
        BusinessException emptySelect = assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(
                emptyOptionSchema, optionGraph, Map.of("choice", "OLD")
        ));
        assertEquals("workflow.form.field_option_invalid", emptySelect.getMessageCode());
        BusinessException emptyRadio = assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(
                emptyOptionSchema, optionGraph, Map.of("level", "HIGH")
        ));
        assertEquals("workflow.form.field_option_invalid", emptyRadio.getMessageCode());
        BusinessException emptyCheckbox = assertThrows(BusinessException.class, () -> service.filterAndValidateForStart(
                emptyOptionSchema, optionGraph, Map.of("tags", List.of("A"))
        ));
        assertEquals("workflow.form.field_option_invalid", emptyCheckbox.getMessageCode());
        BusinessException publishBlocked = assertThrows(BusinessException.class,
                () -> service.validateStaticOptionDefinitionsForPublish(emptyOptionSchema));
        assertEquals("workflow.definition.form_static_options_required", publishBlocked.getMessageCode());

        // WF-25：审批节点必填开关首次显式选择关闭（false + base=null）应通过，另一人已改为 true 时报 409 冲突
        WorkflowGraph requiredSwitchGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode(
                                "start_1", "START", "开始", Map.of(),
                                Map.of("fieldPermissions", Map.of("flag", "HIDDEN"))
                        ),
                        new WorkflowGraph.WorkflowNode(
                                "approve_1", "APPROVAL", "审批", Map.of(),
                                Map.of("fieldPermissions", Map.of("flag", "REQUIRED"))
                        )
                ),
                List.of()
        );
        WorkflowFormService.FormMergeResult explicitFalse = service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        switchSchema, requiredSwitchGraph, "approve_1", Map.of(),
                        Map.of("flag", false), true, nullBase
                )
        );
        assertEquals(Boolean.FALSE, explicitFalse.mergedFormData().get("flag"));
        assertEquals(1, explicitFalse.changes().size());

        BusinessException requiredSwitchConflict = assertThrows(BusinessException.class, () -> service.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        switchSchema, requiredSwitchGraph, "approve_1", Map.of("flag", true),
                        Map.of("flag", false), true, nullBase
                )
        ));
        assertEquals(409, requiredSwitchConflict.getCode());
        assertEquals("workflow.form.field_concurrent_conflict", requiredSwitchConflict.getMessageCode());
    }

    private WorkflowGraph sampleGraph() {
        WorkflowGraph.WorkflowNode start = new WorkflowGraph.WorkflowNode(
                "start_1", "START", "开始", Map.of(),
                Map.of("fieldPermissions", Map.of("secretNote", "HIDDEN"))
        );
        WorkflowGraph.WorkflowNode approve = new WorkflowGraph.WorkflowNode(
                "approve_1", "APPROVAL", "部门审批", Map.of(),
                Map.of("fieldPermissions", Map.of(
                        "title", "READONLY",
                        "amount", "EDIT",
                        "comment", "REQUIRED",
                        "secretNote", "HIDDEN"
                ))
        );
        return new WorkflowGraph(List.of(start, approve), List.of());
    }
}
