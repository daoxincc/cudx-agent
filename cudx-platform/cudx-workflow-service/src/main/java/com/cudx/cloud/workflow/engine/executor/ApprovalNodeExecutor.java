package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.TaskTimeoutAction;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 人工审批节点执行器：按单签/或签/会签/依次审批策略创建待办任务，推送站内信并挂起流程等待审批。
 */
@Slf4j
@Component
public class ApprovalNodeExecutor implements NodeExecutor {

    private final WfTaskMapper taskMapper;
    private final NoticeSender noticeSender;
    private final WorkflowParticipantResolver participantResolver;
    private final WorkflowListenerDispatcher listenerDispatcher;
    private WfControlledActionMapper controlledActionMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 注入受控外部动作 Mapper（可选，兼容轻量单元测试）。 */
    @Autowired(required = false)
    public void setControlledActionMapper(WfControlledActionMapper controlledActionMapper) {
        this.controlledActionMapper = controlledActionMapper;
    }

    public ApprovalNodeExecutor(
            WfTaskMapper taskMapper,
            NoticeSender noticeSender,
            WorkflowParticipantResolver participantResolver,
            WorkflowListenerDispatcher listenerDispatcher
    ) {
        this.taskMapper = taskMapper;
        this.noticeSender = noticeSender;
        this.participantResolver = participantResolver;
        this.listenerDispatcher = listenerDispatcher;
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.APPROVAL;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        ApprovalMode mode = parseApprovalMode(config.get("approvalMode"));
        WfInstanceEntity instance = context.instance();

        List<WorkflowParticipantResolver.ResolvedParticipant> resolved = participantResolver.resolve(
                instance, config, WorkflowParticipantResolver.TargetKeys.APPROVAL);
        List<String> assigneeIds = new ArrayList<>();
        List<String> assigneeNames = new ArrayList<>();
        for (WorkflowParticipantResolver.ResolvedParticipant p : resolved) {
            assigneeIds.add(p.userId());
            assigneeNames.add(p.displayName());
        }

        if (assigneeIds.isEmpty()) {
            // 严禁审批人解析为空时默认兜底回退给发起人自审，返回显式失败由引擎持久化 FAILED 状态（外部写入为零）
            log.warn("审批节点未解析到有效审批人，已安全阻断且不回退给发起人: nodeId={}, instanceId={}",
                    context.node().id(), instance.getId());
            return NodeExecutionResult.failed("审批节点未解析到有效审批人，已阻断流程执行");
        }

        UUID boundActionId = bindControlledActionIfConfigured(context, config);
        if (boundActionId != null && TaskTimeoutAction.parseOrDefault(config.get("timeoutAction")) == TaskTimeoutAction.AUTO_APPROVE) {
            return NodeExecutionResult.failed("受控写流程审批节点禁止配置超时自动通过（AUTO_APPROVE）");
        }

        Integer timeoutHours = parsePositiveInt(config.get("timeoutHours"));
        Integer remindHours = parsePositiveInt(config.get("remindHours"));
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime dueAt = timeoutHours != null ? now.plusHours(timeoutHours) : null;
        OffsetDateTime remindAt = remindHours != null ? now.plusHours(remindHours) : null;

        List<String> notifiedUserIds = new ArrayList<>();
        for (int i = 0; i < assigneeIds.size(); i++) {
            String uid = assigneeIds.get(i);
            String uname = i < assigneeNames.size() && !assigneeNames.get(i).isBlank()
                    ? assigneeNames.get(i) : uid;
            String taskStatus = (mode == ApprovalMode.SEQUENTIAL && i > 0)
                    ? WorkflowTaskStatus.WAITING_TURN.name()
                    : WorkflowTaskStatus.PENDING.name();

            WfTaskEntity task = new WfTaskEntity();
            task.setId(UuidV7Util.nextId());
            task.setTenantId(instance.getTenantId());
            task.setOrgId(instance.getOrgId());
            task.setInstanceId(instance.getId());
            task.setNodeExecutionId(context.nodeExecution().getId());
            task.setFlowName(instance.getFlowName());
            task.setInstanceTitle(instance.getTitle());
            task.setStarterName(instance.getStarterName());
            task.setNodeId(context.node().id());
            task.setNodeName(context.node().label() != null ? context.node().label() : context.node().id());
            task.setAssigneeId(uid);
            task.setAssigneeName(uname);
            task.setApprovalMode(mode.name());
            task.setSequenceOrder(i + 1);
            task.setStatus(taskStatus);
            task.setComment("");
            task.setActionId(boundActionId);
            task.setRemindAt(remindAt);
            task.setDueAt(dueAt);
            taskMapper.insert(task);

            if (WorkflowTaskStatus.PENDING.name().equals(taskStatus)) {
                notifiedUserIds.add(uid);
                listenerDispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                        instance, context.node(), WorkflowListenerEventType.TASK_CREATED,
                        task.getId(), uid, uname, "", context.variables()));
            }
        }

        sendTodoNotification(instance, context.node().label(), notifiedUserIds);

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("approvalMode", mode.name());
        output.put("assigneeCount", assigneeIds.size());
        output.put("assigneeNames", assigneeNames);
        return NodeExecutionResult.waitHuman(output);
    }

    /**
     * 向审批人发送待审批站内信通知，发送异常仅记告警不阻断主流程。
     *
     * @param instance  流程实例
     * @param nodeLabel 审批节点名称
     * @param userIds   待通知审批人 ID 列表
     */
    private void sendTodoNotification(WfInstanceEntity instance, String nodeLabel, List<String> userIds) {
        if (userIds.isEmpty()) {
            return;
        }
        try {
            NoticeSendCommand command = new NoticeSendCommand(
                    instance.getTenantId(),
                    instance.getOrgId(),
                    "wf-task-" + instance.getId() + "-" + System.currentTimeMillis(),
                    NoticeCategory.APPROVAL,
                    NoticeLevel.INFO,
                    NoticeChannel.INBOX,
                    "待审批：" + instance.getTitle(),
                    "您有新的流程审批任务【" + instance.getFlowName() + " - " + nodeLabel + "】，发起人：" + instance.getStarterName(),
                    userIds,
                    "WORKFLOW_TASK",
                    instance.getId().toString(),
                    "/workflow/tasks",
                    instance.getStarterId(),
                    instance.getStarterName(),
                    Map.of("instanceId", instance.getId().toString(), "flowCode", instance.getFlowCode())
            );
            noticeSender.send(command);
        } catch (Exception ex) {
            log.warn("发送工作流审批待办通知失败: instanceId={}, error={}",
                    instance.getId(), ex.getMessage());
        }
    }

    /**
     * 解析审批模式枚举，缺失或非法时默认按或签（ANY）处理。
     *
     * @param raw 原始审批模式配置
     * @return 审批模式枚举
     */
    private ApprovalMode parseApprovalMode(Object raw) {
        if (raw == null) {
            return ApprovalMode.ANY;
        }
        try {
            return ApprovalMode.valueOf(String.valueOf(raw).trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return ApprovalMode.ANY;
        }
    }

    /**
     * 从配置对象中提取去空后的字符串列表。
     *
     * @param raw 原始配置值
     * @return 字符串列表
     */
    private List<String> extractStringList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (item != null && !String.valueOf(item).isBlank()) {
                result.add(String.valueOf(item).trim());
            }
        }
        return result;
    }

    /**
     * 若审批节点声明了受控外部动作绑定（配置了 {@code controlledActionCode}），
     * 在创建审批待办前落库最小受控动作记录并固化规范化参数哈希与对象版本快照。
     *
     * @param context 节点执行上下文
     * @param config  审批节点配置映射
     * @return 新建受控动作记录 ID，未配置受控动作时返回 null
     */
    @SuppressWarnings("unchecked")
    private UUID bindControlledActionIfConfigured(NodeExecutionContext context, Map<String, Object> config) {
        Object rawCode = config.get("controlledActionCode");
        if (rawCode == null || String.valueOf(rawCode).isBlank() || controlledActionMapper == null) {
            return null;
        }
        WfInstanceEntity instance = context.instance();
        String actionCode = String.valueOf(rawCode).trim();
        String actionVersion = config.get("controlledActionVersion") != null
                && !String.valueOf(config.get("controlledActionVersion")).isBlank()
                ? String.valueOf(config.get("controlledActionVersion")).trim()
                : "v1";
        String endpointCode = config.get("controlledEndpointCode") != null
                ? String.valueOf(config.get("controlledEndpointCode")).trim()
                : "";

        Map<String, Object> vars = context.variables() != null ? context.variables() : Map.of();
        Map<String, Object> actionDraft = vars.get("controlledAction") instanceof Map<?, ?> m
                ? new TreeMap<>((Map<String, Object>) m)
                : (vars.get("start") instanceof Map<?, ?> sm ? new TreeMap<>((Map<String, Object>) sm) : new TreeMap<>());

        String bizObjectId = actionDraft.get("bizObjectId") != null
                ? String.valueOf(actionDraft.get("bizObjectId")).trim()
                : (instance.getBizKey() != null ? instance.getBizKey() : "");
        String bizObjectVersion = actionDraft.get("bizObjectVersion") != null
                ? String.valueOf(actionDraft.get("bizObjectVersion")).trim()
                : "";
        String normalizedJson;
        try {
            normalizedJson = objectMapper.writeValueAsString(
                    ControlledActionTokenSigner.canonicalizeValue(actionDraft));
        } catch (Exception ex) {
            normalizedJson = "{}";
        }
        String paramsHash = ControlledActionTokenSigner.sha256Hex(normalizedJson);

        OffsetDateTime now = OffsetDateTime.now();
        UUID actionId = UuidV7Util.nextId();
        WfControlledActionEntity action = new WfControlledActionEntity();
        action.setId(actionId);
        action.setTenantId(instance.getTenantId());
        action.setOrgId(instance.getOrgId());
        action.setInstanceId(instance.getId());
        action.setNodeExecutionId(context.nodeExecution().getId());
        // P0：创建受控动作时固化提出该动作的来源 Agent 与节点执行 ID，避免并行分支中后续其他 Agent 覆盖归属
        bindSourceAgentFromUpstream(context, config, vars, action);
        action.setActionCode(actionCode);
        action.setActionVersion(actionVersion);
        action.setEndpointCode(endpointCode);
        action.setBizObjectId(bizObjectId);
        action.setBizObjectVersion(bizObjectVersion);
        action.setNormalizedParams(normalizedJson);
        action.setParamsHash(paramsHash);
        action.setStarterId(instance.getStarterId() != null ? instance.getStarterId() : "");
        action.setStatus(ControlledActionStatus.PENDING_APPROVAL.name());
        action.setWritebackStatus(ControlledActionWritebackStatus.PENDING.name());
        action.setAttemptCount(0);
        controlledActionMapper.insert(action);
        return actionId;
    }

    /**
     * 在创建受控动作时固化提出该动作的来源 Agent 应用 ID、编码与节点执行 ID（Wave 1 G1 P0）：
     * 优先按审批节点配置的 {@code sourceAgentNodeId} 读取节点输出；其次按图入边查找唯一上游 {@code AI_AGENT} 节点。
     *
     * @param context 节点执行上下文
     * @param config  审批节点配置映射
     * @param vars    当前流程上下文变量映射
     * @param action  待填充来源信息的受控动作实体
     */
    private void bindSourceAgentFromUpstream(
            NodeExecutionContext context,
            Map<String, Object> config,
            Map<String, Object> vars,
            WfControlledActionEntity action
    ) {
        String sourceNodeId = config.get("sourceAgentNodeId") != null
                ? String.valueOf(config.get("sourceAgentNodeId")).trim() : "";
        if (sourceNodeId.isEmpty() && context.graph() != null && context.graph().edges() != null
                && context.node() != null) {
            List<String> upstreamAgentIds = new ArrayList<>();
            for (var edge : context.graph().edges()) {
                if (context.node().id().equals(edge.target()) && edge.source() != null) {
                    var srcNode = context.graph().findNode(edge.source());
                    if (srcNode != null && WorkflowNodeType.AI_AGENT.name().equalsIgnoreCase(srcNode.type())) {
                        upstreamAgentIds.add(srcNode.id());
                    }
                }
            }
            if (upstreamAgentIds.size() == 1) {
                sourceNodeId = upstreamAgentIds.getFirst();
            }
        }
        if (sourceNodeId.isEmpty()) {
            return;
        }
        if (vars.get(sourceNodeId) instanceof Map<?, ?> nodeOut
                && nodeOut.get("_serverMeta") instanceof Map<?, ?> serverMeta) {
            // P0：仅信任服务端受保护的 _serverMeta，绝不读取可能被模型 structuredData 污染的顶层字段
            action.setSourceAgentAppId(parseUuidSafe(serverMeta.get("agentAppId")));
            if (serverMeta.get("agentAppCode") != null && !String.valueOf(serverMeta.get("agentAppCode")).isBlank()) {
                action.setSourceAgentAppCode(String.valueOf(serverMeta.get("agentAppCode")).trim());
            }
            action.setSourceAgentNodeExecId(parseUuidSafe(serverMeta.get("nodeExecutionId")));
        }
        // 若节点输出未包含（如测试直接构图），回退读取上游 AI_AGENT 节点静态配置
        if (action.getSourceAgentAppId() == null
                && (action.getSourceAgentAppCode() == null || action.getSourceAgentAppCode().isBlank())
                && context.graph() != null) {
            var srcNode = context.graph().findNode(sourceNodeId);
            if (srcNode != null) {
                Map<String, Object> srcCfg = srcNode.safeConfig();
                action.setSourceAgentAppId(parseUuidSafe(srcCfg.get("agentAppId")));
                if (srcCfg.get("agentAppCode") != null && !String.valueOf(srcCfg.get("agentAppCode")).isBlank()) {
                    action.setSourceAgentAppCode(String.valueOf(srcCfg.get("agentAppCode")).trim());
                }
            }
        }
    }

    /**
     * 安全解析 UUID 对象，非法或为空时返回 null。
     *
     * @param raw 原始对象
     * @return UUID 或 null
     */
    private UUID parseUuidSafe(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 解析正整数配置，非正数或非法格式时返回 null。
     *
     * @param raw 原始配置值
     * @return 正整数或 null
     */
    private Integer parsePositiveInt(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            int val = Integer.parseInt(String.valueOf(raw).trim());
            return val > 0 ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
