package com.cudx.cloud.workflow.service.impl;

import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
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

    private static final String JOIN_STATUS_ALREADY_JOINED = "ALREADY_JOINED";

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
     * @param formSchema    表单 Schema JSON
     * @param graph         流程定义图模型
     * @param executions    节点执行轨迹列表
     * @param tasks         审批任务列表
     * @param isCcRecipient 当前查看用户是否为该流程实例的抄送接收人
     */
    public record DetailPermissionContext(
            String formSchema,
            WorkflowGraph graph,
            List<WfNodeExecutionEntity> executions,
            List<WfTaskEntity> tasks,
            boolean isCcRecipient
    ) {
        /**
         * 便捷构造方法（默认非抄送接收人）。
         *
         * @param formSchema 表单 Schema JSON
         * @param graph      流程定义图模型
         * @param executions 节点执行轨迹列表
         * @param tasks      审批任务列表
         */
        public DetailPermissionContext(
                String formSchema,
                WorkflowGraph graph,
                List<WfNodeExecutionEntity> executions,
                List<WfTaskEntity> tasks
        ) {
            this(formSchema, graph, executions, tasks, false);
        }
    }

    /**
     * 按查看身份与节点解析表单字段权限：
     * 1. 传入当前用户（或管理员）的有效 taskId：待办按节点原始权限，已办/历史任务仅保留 HIDDEN，其余降级为 READONLY；
     * 2. 未传 taskId（或 taskId 无效）：
     *    - 管理员、全局数据权限（canAccessAllOrgs）或抄送接收人：取全流程已完成表单节点的可见并集并降级为 READONLY；
     *    - 发起人及/或审批任务经办人：仅取本人所属节点（START 及本人经办任务节点）的可见并集并降级为 READONLY，避免去掉 taskId 绕过节点隐藏字段；
     *    - 纯部门数据权限查看者：仅按 START 节点权限降级为 READONLY。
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
                        && ((user != null && user.userId() != null && user.userId().equals(task.getAssigneeId()))
                        || isAdmin(user))) {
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
        if (isAdmin(user) || (user != null && user.canAccessAllOrgs()) || ctx.isCcRecipient()) {
            return resolveCompletedNodesUnionPermissions(ctx);
        }
        return resolveViewerScopedPermissions(user, instance, ctx);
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
     * 对业务视图下的并行汇聚节点轨迹做同一轮次合并（兼容历史数据中同一轮次产生多条 WAITING_JOIN / COMPLETED 的情况）。
     * <p>
     * 同一轮次的汇聚节点首条到达时新建为“等待汇聚”，全部到达后更新为“已完成”并累计完整等待时长；
     * 对于 JOIN(ANY) 场景下已完成后的迟到分支（ALREADY_JOINED）记录直接忽略。
     *
     * @param executions 原始节点执行轨迹列表（按开始时间升序）
     * @param graph      流程定义图模型
     * @return 合并整理后的业务视图执行轨迹列表
     */
    public List<WfNodeExecutionEntity> consolidateJoinExecutions(
            List<WfNodeExecutionEntity> executions,
            WorkflowGraph graph
    ) {
        if (executions == null || executions.isEmpty()) {
            return List.of();
        }
        List<WfNodeExecutionEntity> result = new ArrayList<>(executions.size());
        Map<String, WfNodeExecutionEntity> activeJoinByNodeId = new LinkedHashMap<>();
        Set<String> completedJoinNodeIds = new LinkedHashSet<>();

        for (WfNodeExecutionEntity exec : executions) {
            if (!isJoinExecution(exec, graph)) {
                result.add(exec);
                continue;
            }
            String nodeId = exec.getNodeId();
            String status = exec.getStatus();
            Map<String, Object> outputMap = readJsonMap(exec.getOutputData());

            if (WorkflowNodeExecutionStatus.WAITING_JOIN.name().equalsIgnoreCase(status)
                    && JOIN_STATUS_ALREADY_JOINED.equals(String.valueOf(outputMap.get("status")))
                    && completedJoinNodeIds.contains(nodeId)) {
                continue;
            }

            WfNodeExecutionEntity existing = activeJoinByNodeId.get(nodeId);
            if (WorkflowNodeExecutionStatus.WAITING_JOIN.name().equalsIgnoreCase(status)) {
                if (existing == null) {
                    WfNodeExecutionEntity copy = copyExecution(exec);
                    copy.setFinishedAt(null);
                    activeJoinByNodeId.put(nodeId, copy);
                    result.add(copy);
                } else {
                    existing.setOutputData(exec.getOutputData());
                    existing.setFinishedAt(null);
                    existing.setDurationMs(computeDurationMs(existing.getStartedAt(), exec.getStartedAt(), existing.getDurationMs()));
                }
                continue;
            }

            if (WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(status)) {
                completedJoinNodeIds.add(nodeId);
                if (existing != null) {
                    OffsetDateTime end = exec.getFinishedAt() != null ? exec.getFinishedAt() : exec.getStartedAt();
                    existing.setStatus(WorkflowNodeExecutionStatus.COMPLETED.name());
                    existing.setOutputData(exec.getOutputData());
                    existing.setTokenUsage(exec.getTokenUsage());
                    existing.setErrorMessage(exec.getErrorMessage());
                    existing.setFinishedAt(end);
                    existing.setDurationMs(computeDurationMs(existing.getStartedAt(), end, exec.getDurationMs()));
                    activeJoinByNodeId.remove(nodeId);
                } else {
                    result.add(exec);
                }
                continue;
            }

            activeJoinByNodeId.remove(nodeId);
            result.add(exec);
        }
        return result;
    }

    /**
     * 判断节点执行记录是否属于并行汇聚（JOIN）节点。
     *
     * @param exec  节点执行记录
     * @param graph 流程定义图模型
     * @return 属于并行汇聚节点返回 {@code true}
     */
    private boolean isJoinExecution(WfNodeExecutionEntity exec, WorkflowGraph graph) {
        if (exec == null) {
            return false;
        }
        if (WorkflowNodeExecutionStatus.WAITING_JOIN.name().equalsIgnoreCase(exec.getStatus())) {
            return true;
        }
        if (!WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(exec.getNodeType())) {
            return false;
        }
        if (graph != null && exec.getNodeId() != null) {
            WorkflowGraph.WorkflowNode node = graph.findNode(exec.getNodeId());
            if (node != null
                    && ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.JOIN) {
                return true;
            }
        }
        Map<String, Object> output = readJsonMap(exec.getOutputData());
        return ParallelGatewayMode.JOIN.name().equalsIgnoreCase(String.valueOf(output.getOrDefault("mode", "")));
    }

    /**
     * 浅拷贝节点执行记录，避免合并视图时直接修改原始持久化实体。
     *
     * @param src 原始节点执行记录
     * @return 拷贝后的节点执行记录
     */
    private WfNodeExecutionEntity copyExecution(WfNodeExecutionEntity src) {
        WfNodeExecutionEntity copy = new WfNodeExecutionEntity();
        copy.setId(src.getId());
        copy.setTenantId(src.getTenantId());
        copy.setInstanceId(src.getInstanceId());
        copy.setNodeId(src.getNodeId());
        copy.setNodeName(src.getNodeName());
        copy.setNodeType(src.getNodeType());
        copy.setStatus(src.getStatus());
        copy.setInputData(src.getInputData());
        copy.setOutputData(src.getOutputData());
        copy.setTokenUsage(src.getTokenUsage());
        copy.setDurationMs(src.getDurationMs());
        copy.setErrorMessage(src.getErrorMessage());
        copy.setStartedAt(src.getStartedAt());
        copy.setFinishedAt(src.getFinishedAt());
        return copy;
    }

    /**
     * 计算开始与结束时间之间的耗时（毫秒），时间不完整时回退使用兜底值。
     *
     * @param start    开始时间
     * @param end      结束时间
     * @param fallback 兜底耗时（毫秒）
     * @return 非负耗时（毫秒）
     */
    private long computeDurationMs(OffsetDateTime start, OffsetDateTime end, Long fallback) {
        if (start != null && end != null) {
            return Math.max(0L, end.toInstant().toEpochMilli() - start.toInstant().toEpochMilli());
        }
        return fallback != null ? Math.max(0L, fallback) : 0L;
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

    /**
     * 按非管理员/非抄送查看者本人所属节点（发起人对应 START，任务经办人对应其经办节点）计算可见字段并集并降级为只读；
     * 纯部门数据权限查看者（既非发起人也非任务经办人）仅按 START 节点权限降级为只读。
     *
     * @param user     当前查看用户
     * @param instance 流程实例
     * @param ctx      详情权限解析上下文
     * @return 字段权限映射
     */
    private Map<String, String> resolveViewerScopedPermissions(
            UserContext user,
            WfInstanceEntity instance,
            DetailPermissionContext ctx
    ) {
        Set<String> ownedNodeIds = new LinkedHashSet<>();
        String userId = user != null ? user.userId() : null;
        if (userId != null && instance != null && userId.equals(instance.getStarterId())) {
            WorkflowGraph.WorkflowNode startNode = ctx.graph() != null ? ctx.graph().findStartNode() : null;
            if (startNode != null && startNode.id() != null && !startNode.id().isBlank()) {
                ownedNodeIds.add(startNode.id());
            }
        }
        if (userId != null && instance != null && ctx.tasks() != null) {
            for (WfTaskEntity task : ctx.tasks()) {
                if (instance.getId().equals(task.getInstanceId())
                        && userId.equals(task.getAssigneeId())
                        && task.getNodeId() != null
                        && !task.getNodeId().isBlank()) {
                    ownedNodeIds.add(task.getNodeId());
                }
            }
        }
        if (ownedNodeIds.isEmpty()) {
            Map<String, String> startPerms = workflowFormService.resolveStartPermissionNames(
                    ctx.formSchema(), ctx.graph());
            return downgradeNonHiddenToReadonly(startPerms);
        }
        return resolveNodesUnionPermissions(ctx, ownedNodeIds);
    }

    /**
     * 计算已流转完成的表单节点（START/APPROVAL）的字段可见性并集，并统一降级为只读（未流转时回退到开始节点权限）。
     *
     * @param ctx 详情权限解析上下文
     * @return 字段权限并集映射
     */
    private Map<String, String> resolveCompletedNodesUnionPermissions(DetailPermissionContext ctx) {
        Set<String> completedFormNodeIds = new LinkedHashSet<>();
        if (ctx.executions() != null) {
            for (WfNodeExecutionEntity exec : ctx.executions()) {
                if (!WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(exec.getStatus())) {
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
        return resolveNodesUnionPermissions(ctx, completedFormNodeIds);
    }

    /**
     * 对指定节点集合的字段可见性取并集（任一节点非 HIDDEN 即为 READONLY，否则保持 HIDDEN）。
     *
     * @param ctx     详情权限解析上下文
     * @param nodeIds 目标节点 ID 集合
     * @return 字段权限并集映射
     */
    private Map<String, String> resolveNodesUnionPermissions(DetailPermissionContext ctx, Set<String> nodeIds) {
        Map<String, String> unionPerms = new LinkedHashMap<>();
        for (String nodeId : nodeIds) {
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

    /**
     * 将字段权限映射中所有非 HIDDEN 字段降级为 READONLY，用于已办或只读详情视角。
     *
     * @param perms 原始字段权限映射
     * @return 降级后的字段权限映射
     */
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

    /**
     * 将 JSON 字符串安全解析为有序键值映射，解析失败时记录告警并返回空映射。
     *
     * @param json JSON 字符串
     * @return 有序键值映射
     */
    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("解析工作流 JSON 映射失败，原因：{}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 将对象安全序列化为 JSON 字符串，失败时记录告警并回退为 {@code "{}"}。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("序列化工作流载荷失败，原因：{}", ex.getMessage());
            return "{}";
        }
    }

    /**
     * 判断指定节点是否为流程开始（START）节点。
     *
     * @param graph  流程定义图模型
     * @param nodeId 节点 ID
     * @return 为开始节点返回 {@code true}
     */
    private boolean isStartNode(WorkflowGraph graph, String nodeId) {
        if (graph == null || nodeId == null || nodeId.isBlank()) {
            return false;
        }
        WorkflowGraph.WorkflowNode node = graph.findNode(nodeId);
        return node != null && WorkflowNodeType.START.name().equalsIgnoreCase(node.type());
    }

    /**
     * 判断当前用户是否具备管理员身份或系统内置管理员角色。
     *
     * @param user 当前登录用户上下文
     * @return 拥有管理员身份或角色返回 {@code true}
     */
    private boolean isAdmin(UserContext user) {
        return user != null && (user.admin()
                || (user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase)));
    }
}
