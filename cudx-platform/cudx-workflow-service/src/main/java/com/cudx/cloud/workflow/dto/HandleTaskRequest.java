package com.cudx.cloud.workflow.dto;

import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.workflow.support.ExactNumberMapDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.Map;

/**
 * 人工审批任务办理请求（同意 / 驳回，支持提交当前节点可修改的表单字段）。
 *
 * @param action       审批动作（APPROVE / REJECT）
 * @param comment      审批意见
 * @param formData     审批人实际修改的表单字段增量（后端按当前节点权限白名单过滤）
 * @param baseFormData 审批人打开任务详情时看到的对应字段基线原值（选填；用于会签并发修改同一字段时检测冲突）
 */
public record HandleTaskRequest(
        TaskHandleAction action,
        String comment,
        @JsonDeserialize(using = ExactNumberMapDeserializer.class)
        Map<String, Object> formData,
        @JsonDeserialize(using = ExactNumberMapDeserializer.class)
        Map<String, Object> baseFormData
) {
    /**
     * 兼容历史 3 参数构造器（不携带基线原值）。
     */
    public HandleTaskRequest(
            TaskHandleAction action,
            String comment,
            Map<String, Object> formData
    ) {
        this(action, comment, formData, null);
    }
}
