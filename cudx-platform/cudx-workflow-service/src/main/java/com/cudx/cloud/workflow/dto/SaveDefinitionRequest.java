package com.cudx.cloud.workflow.dto;

import java.util.UUID;

/**
 * 新建或更新流程定义基本信息请求。
 *
 * @param flowCode    流程编码（创建时必填，租户内唯一）
 * @param flowName    流程名称
 * @param category    流程分类（APPROVAL / AI_PIPELINE / HYBRID）
 * @param icon        图标名称
 * @param description 流程描述
 * @param costOrgId   该流程产生的 AI 成本归属组织 ID（可选，留空时回退发起组织）
 */
public record SaveDefinitionRequest(
        String flowCode,
        String flowName,
        String category,
        String icon,
        String description,
        UUID costOrgId
) {}
