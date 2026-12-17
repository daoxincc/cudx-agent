package com.cudx.cloud.workflow.dto;

import java.util.Map;
import java.util.UUID;

/**
 * 发起流程所需的已发布版本表单元数据（含开始节点字段权限）。
 *
 * @param definitionId     流程定义 ID
 * @param flowCode         流程编码
 * @param flowName         流程名称
 * @param version          已发布版本号
 * @param formSchema       已发布版本的表单 Schema JSON
 * @param fieldPermissions 开始节点字段权限映射（field -> EDIT/REQUIRED/READONLY/HIDDEN）
 */
public record WorkflowStartMetaVO(
        UUID definitionId,
        String flowCode,
        String flowName,
        Integer version,
        String formSchema,
        Map<String, String> fieldPermissions
) {}
