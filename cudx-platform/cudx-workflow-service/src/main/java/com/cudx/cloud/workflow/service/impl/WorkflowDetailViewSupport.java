package com.cudx.cloud.workflow.service.impl;

import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 工作流实例详情视图协作者：负责按查看身份解析表单字段权限、隐藏字段留痕脱敏与任务审批人展示名补全。
 */
@Slf4j
@Component
public class WorkflowDetailViewSupport {

    private final WorkflowFormService workflowFormService;
    private final WorkflowParticipantResolver participantResolver;
    private final ObjectMapper objectMapper;

    /**
     * 构造方法，注入表单权限服务、参与者解析器与 JSON 序列化器。
     *
     * @param workflowFormService 工作流表单服务
     * @param participantResolver 参与者解析器
     * @param objectMapper        JSON 序列化器
     */
    public WorkflowDetailViewSupport(
            WorkflowFormService workflowFormService,
            WorkflowParticipantResolver participantResolver,
            ObjectMapper objectMapper
    ) {
        this.workflowFormService = workflowFormService;
        this.participantResolver = participantResolver;
        this.objectMapper = objectMapper;
    }

    /**
     * 详情权限解析上下文。
     *
     * @param formSchema 表单 Schema JSON
     * @param graph      流程定义图模型
     * @param executions 节点执行轨迹列表
     * @param tasks      审批任务列表
     */
    public record DetailPermissionContext(
            String formSchema,
            WorkflowGraph graph,
            List<WfNodeExecutionEntity> executions,
            List<WfTaskEntity> tasks
    ) {}

    /**
     * 按查看身份与节点解析表单字段权限：
     * 1. 传入当前用户（或管理员）的 taskId：待办按节点原始权限，已办/历史任务仅保留 HIDDEN，其余降级为 READONLY；
     * 2. 未传 taskId（监控/发起/抄送视角）：按已流转完成的表单节点取可见/可编辑并集并降级为 READONLY。
     *
     * @param user     当前查看用户
     * @param instance 流程实例
     * @param taskId   当前任务 ID（可选）
     * @param ctx      详情权限解析上下文
     * @return 字段权限映射
     */
    public Map<String, String> resolveDetailFieldPermissions(
            UserContext user,
            WfInstanceEntity instance,
            UUID taskId,
            DetailPermissionContext ctx
    ) {
        if (taskId != null && ctx.tasks() != null) {
            for (WfTaskEntity task : ctx.tasks()) {
                if (taskId.equals(task.getId())
                        && instance.getId().equals(task.getInstanceId())
                        && (user.userId().equals(task.getAssigneeId()) || isAdmin(user))) {
                    FieldPermission defaultPerm = isStartNode(ctx.graph(), task.getNodeId())
                            ? FieldPermission.EDIT
                            : FieldPermission.READONLY;
                    Map<String, String> perms = workflowFormService.resolvePermissionNames(
                            ctx.formSchema(), ctx.graph(), task.getNodeId(), defaultPerm);
                    boolean isPending = WorkflowTaskStatus.PENDING.name().equals(task.getStatus());
                    return isPending ? perms : downgradeNonHiddenToReadonly(perms);
                }
            }
        }
        return resolveCompletedNodesUnionPermissions(ctx);
    }

    /**
     * 对节点执行轨迹中的表单修改留痕（formChanges）同步过滤当前视角下 HIDDEN 的字段，防止侧信道泄露。
     *
     * @param executions       节点执行轨迹列表
     * @param fieldPermissions 当前视角的字段权限映射
     */
    @SuppressWarnings("unchecked")
    public void maskHiddenExecutionFormChanges(
            List<WfNodeExecutionEntity> executions,
            Map<String, String> fieldPermissions
    ) {
        if (executions == null || executions.isEmpty() || fieldPermissions == null || fieldPermissions.isEmpty()) {
            return;
        }
        boolean hasHidden = fieldPermissions.values().stream()
                .anyMatch(v -> FieldPermission.HIDDEN.name().equalsIgnoreCase(v));
        if (!hasHidden) {
            return;
        }
        for (WfNodeExecutionEntity exec : executions) {
            String rawOutput = exec.getOutputData();
            if (rawOutput == null || rawOutput.isBlank() || !rawOutput.contains("formChanges")) {
                continue;
            }
            Map<String, Object> outputMap = readJsonMap(rawOutput);
            Object rawFormChanges = outputMap.get("formChanges");
            if (!(rawFormChanges instanceof List<?> entries) || entries.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> filteredEntries = new ArrayList<>();
            boolean modified = false;
            for (Object entryObj : entries) {
                if (!(entryObj instanceof Map<?, ?> entryMap)) {
                    continue;
                }
                Object rawChanges = entryMap.get("changes");
                if (!(rawChanges instanceof List<?> changes)) {
                    continue;
                }
                List<Object> visibleChanges = new ArrayList<>();
                for (Object chgObj : changes) {
                    if (chgObj instanceof Map<?, ?> chgMap) {
                        Object fieldVal = chgMap.get("field");
                        String fieldName = fieldVal != null ? String.valueOf(fieldVal) : "";
                        if (FieldPermission.HIDDEN.name().equalsIgnoreCase(fieldPermissions.get(fieldName))) {
                            modified = true;
                            continue;
                        }
                    }
                    visibleChanges.add(chgObj);
                }
                if (!visibleChanges.isEmpty()) {
                    Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) entryMap);
                    copy.put("changes", visibleChanges);
                    filteredEntries.add(copy);
                } else {
                    modified = true;
                }
            }
            if (modified) {
                if (filteredEntries.isEmpty()) {
                    outputMap.remove("formChanges");
                } else {
                    outputMap.put("formChanges", filteredEntries);
                }
                exec.setOutputData(writeJsonSafe(outputMap));
            }
        }
    }

    /**
     * 对审批任务列表中缺失姓名或仅存了用户 ID 的 {@code assigneeName} 批量补全真实姓名。
     *
     * @param tenantId 租户 ID
     * @param tasks    审批任务列表
     */
    public void enrichTaskAssigneeNames(String tenantId, List<WfTaskEntity> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return;
        }
        Set<String> idsToResolve = new LinkedHashSet<>();
        for (WfTaskEntity task : tasks) {
            String aid = task.getAssigneeId();
            String aname = task.getAssigneeName();
            if (aid != null && !aid.isBlank() && (aname == null || aname.isBlank() || aname.trim().equals(aid.trim()))) {
                idsToResolve.add(aid.trim());
            }
        }
        if (idsToResolve.isEmpty()) {
            return;
        }
        Map<String, String> nameMap = participantResolver.resolveUserDisplayNames(tenantId, idsToResolve);
        if (nameMap.isEmpty()) {
            return;
        }
        for (WfTaskEntity task : tasks) {
            String aid = task.getAssigneeId();
            if (aid != null) {
                String resolved = nameMap.get(aid.trim());
                if (resolved != null && !resolved.isBlank()) {
                    task.setAssigneeName(resolved);
                }
            }
        }
    }

    private Map<String, String> resolveCompletedNodesUnionPermissions(DetailPermissionContext ctx) {
        Set<String> completedFormNodeIds = new LinkedHashSet<>();
        if (ctx.executions() != null) {
            for (WfNodeExecutionEntity exec : ctx.executions()) {
                if (!"COMPLETED".equalsIgnoreCase(exec.getStatus())) {
                    continue;
                }
                if (WorkflowNodeType.START.name().equalsIgnoreCase(exec.getNodeType())
                        || WorkflowNodeType.APPROVAL.name().equalsIgnoreCase(exec.getNodeType())) {
                    if (exec.getNodeId() != null && !exec.getNodeId().isBlank()) {
                        completedFormNodeIds.add(exec.getNodeId());
                    }
                }
            }
        }
        if (completedFormNodeIds.isEmpty()) {
            Map<String, String> startPerms = workflowFormService.resolveStartPermissionNames(
                    ctx.formSchema(), ctx.graph());
            return downgradeNonHiddenToReadonly(startPerms);
        }

        Map<String, String> unionPerms = new LinkedHashMap<>();
        for (String nodeId : completedFormNodeIds) {
            FieldPermission defaultPerm = isStartNode(ctx.graph(), nodeId)
                    ? FieldPermission.EDIT
                    : FieldPermission.READONLY;
            Map<String, String> nodePerms = workflowFormService.resolvePermissionNames(
                    ctx.formSchema(), ctx.graph(), nodeId, defaultPerm);
            for (Map.Entry<String, String> entry : nodePerms.entrySet()) {
                String field = entry.getKey();
                boolean visible = !FieldPermission.HIDDEN.name().equalsIgnoreCase(entry.getValue());
                if (visible) {
                    unionPerms.put(field, FieldPermission.READONLY.name());
                } else {
                    unionPerms.putIfAbsent(field, FieldPermission.HIDDEN.name());
                }
            }
        }
        return unionPerms;
    }

    private Map<String, String> downgradeNonHiddenToReadonly(Map<String, String> perms) {
        Map<String, String> result = new LinkedHashMap<>();
        if (perms == null) {
            return result;
        }
        for (Map.Entry<String, String> entry : perms.entrySet()) {
            String val = entry.getValue();
            if (FieldPermission.HIDDEN.name().equalsIgnoreCase(val)) {
                result.put(entry.getKey(), FieldPermission.HIDDEN.name());
            } else {
                result.put(entry.getKey(), FieldPermission.READONLY.name());
            }
        }
        return result;
    }

    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("Failed to parse workflow JSON map: {}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private String writeJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize workflow payload: {}", ex.getMessage());
            return "{}";
        }
    }

    private boolean isStartNode(WorkflowGraph graph, String nodeId) {
        if (graph == null || nodeId == null || nodeId.isBlank()) {
            return false;
        }
        WorkflowGraph.WorkflowNode node = graph.findNode(nodeId);
        return node != null && WorkflowNodeType.START.name().equalsIgnoreCase(node.type());
    }

    private boolean isAdmin(UserContext user) {
        return user != null && user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase);
    }
}
