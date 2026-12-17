package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流节点与任务业务监听触发事件类型。
 */
public enum WorkflowListenerEventType {

    /** 进入节点执行前 */
    NODE_ENTER,

    /** 节点执行完成后（START 节点即流程发起成功，END 节点即流程审批通过归档） */
    NODE_COMPLETE,

    /** 人工审批待办任务生成时 */
    TASK_CREATED,

    /** 人工审批任务同意时 */
    TASK_APPROVED,

    /** 人工审批任务驳回/退回时 */
    TASK_REJECTED;

    /**
     * 安全解析事件类型，无法识别返回 null。
     *
     * @param raw 原始字符串
     * @return 事件类型枚举
     */
    public static WorkflowListenerEventType parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return WorkflowListenerEventType.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
