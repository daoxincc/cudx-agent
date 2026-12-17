package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流业务监听器失败容错策略。
 */
public enum WorkflowListenerFailurePolicy {

    /** 阻断当前审批或流转并回滚事务（仅同步模式生效） */
    BLOCK,

    /** 记录失败日志但继续推进主流程 */
    IGNORE,

    /** 记录失败日志供流程监控页面一键重试补偿 */
    RETRY;

    public static WorkflowListenerFailurePolicy parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return IGNORE;
        }
        try {
            return WorkflowListenerFailurePolicy.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return IGNORE;
        }
    }
}
