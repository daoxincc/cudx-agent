package com.cudx.cloud.workflow.dto;

import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.workflow.form.ExactNumberMapDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.Map;

/**
 * 人工审批任务办理请求（同意 / 驳回，支持提交当前节点可修改的表单字段）。
 *
 * @param action   审批动作（APPROVE / REJECT）
 * @param comment  审批意见
 * @param formData 审批人修改后的表单数据（后端按当前节点权限白名单过滤）
 */
public record HandleTaskRequest(
        TaskHandleAction action,
        String comment,
        @JsonDeserialize(using = ExactNumberMapDeserializer.class)
        Map<String, Object> formData
) {}
