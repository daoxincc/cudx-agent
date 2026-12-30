package com.cudx.cloud.workflow.enums;

import java.util.Locale;

/**
 * 工作流流程定义业务分类枚举。
 */
public enum WorkflowDefinitionCategory {
    /** 业务审批类流程 */
    APPROVAL,
    /** AI 自动化编排流水线 */
    AI_PIPELINE,
    /** 人工审批与 AI 编排混合流程 */
    HYBRID;

    /**
     * 安全解析流程分类，空值或非法值默认回退为 {@link #APPROVAL}。
     *
     * @param raw 原始分类字符串
     * @return 解析后的流程分类枚举
     */
    public static WorkflowDefinitionCategory parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return APPROVAL;
        }
        try {
            return WorkflowDefinitionCategory.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return APPROVAL;
        }
    }
}
