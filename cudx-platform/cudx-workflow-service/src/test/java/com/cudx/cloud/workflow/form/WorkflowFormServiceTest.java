package com.cudx.cloud.workflow.form;

import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WorkflowFormService} 自定义表单解析、权限控制、服务端校验与脱敏单元测试。
 */
class WorkflowFormServiceTest {

    private final WorkflowFormService service = new WorkflowFormService(new ObjectMapper());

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
        assertEquals(200, result.mergedFormData().get("amount"));
        assertEquals("同意采购", result.mergedFormData().get("comment"));
        assertEquals(2, result.changes().size());

        // 脱敏：移除 HIDDEN 字段
        Map<String, String> perms = service.resolvePermissionNames(V2_SCHEMA, graph, "approve_1", FieldPermission.READONLY);
        Map<String, Object> masked = service.maskHiddenFields(result.mergedFormData(), perms);
        assertFalse(masked.containsKey("secretNote"));
        assertTrue(masked.containsKey("title"));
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
