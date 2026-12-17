package com.cudx.cloud.workflow.dto;

/**
 * 人工审批任务转办请求。
 *
 * @param targetUserId   目标接收人用户 ID
 * @param targetUserName 目标接收人姓名
 * @param comment        转办说明
 */
public record TransferTaskRequest(
        String targetUserId,
        String targetUserName,
        String comment
) {}
