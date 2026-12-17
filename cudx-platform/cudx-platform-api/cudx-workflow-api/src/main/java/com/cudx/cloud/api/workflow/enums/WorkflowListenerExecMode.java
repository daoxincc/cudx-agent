package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流业务监听器执行模式。
 */
public enum WorkflowListenerExecMode {

    /** 同步阻塞执行（支持业务校验阻断审批与变量回写） */
    SYNC,

    /** 异步非阻塞执行（不阻塞主流程审批响应） */
    ASYNC;

    public static WorkflowListenerExecMode parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return SYNC;
        }
        try {
            return WorkflowListenerExecMode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return SYNC;
        }
    }
}
