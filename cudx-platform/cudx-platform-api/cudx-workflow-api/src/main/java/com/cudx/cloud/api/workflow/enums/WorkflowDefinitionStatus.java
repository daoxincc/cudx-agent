package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流流程定义状态枚举。
 */
public enum WorkflowDefinitionStatus {
    /** 草稿态，尚未发布生效版本 */
    DRAFT,
    /** 已发布启用态，允许发起流程实例 */
    PUBLISHED,
    /** 已停用态，禁止发起新流程实例 */
    DISABLED
}
