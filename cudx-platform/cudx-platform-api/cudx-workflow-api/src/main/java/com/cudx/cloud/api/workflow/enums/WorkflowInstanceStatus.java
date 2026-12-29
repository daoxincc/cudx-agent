package com.cudx.cloud.api.workflow.enums;

/**
 * 流程实例运行状态枚举。
 */
public enum WorkflowInstanceStatus {
    /** 自动节点推进中 */
    RUNNING,
    /** 等待人工审批 */
    WAITING_HUMAN,
    /** 等待受控外部动作执行结果或本地回写 */
    WAITING_ACTION,
    /** 正常完成 */
    COMPLETED,
    /** 审批驳回结束 */
    REJECTED,
    /** 发起人撤回或管理员终止 */
    CANCELLED,
    /** 执行异常失败 */
    FAILED
}
