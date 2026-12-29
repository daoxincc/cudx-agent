package com.cudx.cloud.api.workflow.enums;

/**
 * 人工审批任务状态枚举。
 */
public enum WorkflowTaskStatus {
    /** 待当前审批人处理 */
    PENDING,
    /** 依次审批模式中尚未轮到当前审批人 */
    WAITING_TURN,
    /** 已同意 */
    APPROVED,
    /** 已驳回 */
    REJECTED,
    /** 已转办 */
    TRANSFERRED,
    /** 因或签他人已通过/驳回/流程终止而作废 */
    CANCELLED,
    /** 超时未办理已失效 */
    EXPIRED
}
