package com.cudx.cloud.workflow.dto;

import java.util.Map;
import java.util.UUID;

/**
 * 发起流程实例请求。
 *
 * @param definitionId 流程定义 ID
 * @param title        流程实例标题（选填，留空自动生成）
 * @param bizKey       业务单据号（选填）
 * @param formData     发起表单键值数据
 */
public record StartInstanceRequest(
        UUID definitionId,
        String title,
        String bizKey,
        Map<String, Object> formData
) {}
