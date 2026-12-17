package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
            assigneeIds = List.of(instance.getStarterId());
            assigneeNames = List.of(instance.getStarterName() != null ? instance.getStarterName() : instance.getStarterId());
            log.warn("Approval node [{}] resolved no assignees, fallback to starter {}",
                    context.node().id(), instance.getStarterId());
        }

        Integer timeoutHours = parsePositiveInt(config.get("timeoutHours"));
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime dueAt = timeoutHours != null ? now.plusHours(timeoutHours) : null;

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
            task.setDueAt(dueAt);
            task.setCreatedAt(now);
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
            log.warn("Failed to send workflow approval notification for instance {}: {}",
                    instance.getId(), ex.getMessage());
        }
    }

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
