package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.mapper.WfCcRecordMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 抄送节点执行器（CC）：写入抄送记录表并推送站内信，不阻塞流程继续推进。
 */
@Slf4j
@Component
public class CcNodeExecutor implements NodeExecutor {

    private final WfCcRecordMapper ccRecordMapper;
    private final NoticeSender noticeSender;
    private final WorkflowParticipantResolver participantResolver;

    public CcNodeExecutor(
            WfCcRecordMapper ccRecordMapper,
            NoticeSender noticeSender,
            WorkflowParticipantResolver participantResolver
    ) {
        this.ccRecordMapper = ccRecordMapper;
        this.noticeSender = noticeSender;
        this.participantResolver = participantResolver;
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.CC;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        WfInstanceEntity instance = context.instance();
        List<WorkflowParticipantResolver.ResolvedParticipant> resolved = participantResolver.resolve(
                instance, config, WorkflowParticipantResolver.TargetKeys.CC);
        List<String> userIds = new ArrayList<>();
        List<String> userNames = new ArrayList<>();
        for (WorkflowParticipantResolver.ResolvedParticipant p : resolved) {
            userIds.add(p.userId());
            userNames.add(p.displayName());
        }
        OffsetDateTime now = OffsetDateTime.now();

        for (int i = 0; i < userIds.size(); i++) {
            String uid = userIds.get(i);
            String uname = i < userNames.size() && !userNames.get(i).isBlank() ? userNames.get(i) : uid;
            WfCcRecordEntity record = new WfCcRecordEntity();
            record.setId(UuidV7Util.nextId());
            record.setTenantId(instance.getTenantId());
            record.setInstanceId(instance.getId());
            record.setFlowName(instance.getFlowName());
            record.setInstanceTitle(instance.getTitle());
            record.setNodeId(context.node().id());
            record.setUserId(uid);
            record.setUserName(uname);
            record.setRead(false);
            ccRecordMapper.insert(record);
        }

        if (!userIds.isEmpty()) {
            sendCcNotification(instance, context.node().label(), userIds);
        }

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("ccCount", userIds.size());
        output.put("ccUserIds", userIds);
        return NodeExecutionResult.continueWith(output);
    }

    /**
     * 向抄送人发送站内信通知，发送失败仅记告警不影响流程推进。
     *
     * @param instance  流程实例
     * @param nodeLabel 抄送节点名称
     * @param userIds   抄送用户 ID 列表
     */
    private void sendCcNotification(WfInstanceEntity instance, String nodeLabel, List<String> userIds) {
        try {
            NoticeSendCommand command = new NoticeSendCommand(
                    instance.getTenantId(),
                    instance.getOrgId(),
                    "wf-cc-" + instance.getId() + "-" + System.currentTimeMillis(),
                    NoticeCategory.APPROVAL,
                    NoticeLevel.INFO,
                    NoticeChannel.INBOX,
                    "流程抄送：" + instance.getTitle(),
                    "流程【" + instance.getFlowName() + " - " + nodeLabel + "】抄送给您，发起人：" + instance.getStarterName(),
                    userIds,
                    "WORKFLOW_CC",
                    instance.getId().toString(),
                    "/workflow/tasks",
                    instance.getStarterId(),
                    instance.getStarterName(),
                    Map.of("instanceId", instance.getId().toString(), "flowCode", instance.getFlowCode())
            );
            noticeSender.send(command);
        } catch (Exception ex) {
            log.warn("发送工作流抄送通知失败: instanceId={}, error={}",
                    instance.getId(), ex.getMessage());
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
}
