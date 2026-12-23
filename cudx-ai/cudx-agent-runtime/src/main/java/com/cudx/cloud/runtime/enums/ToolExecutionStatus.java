package com.cudx.cloud.runtime.enums;

/**
 * Agent 工具调用幂等与人工审批（HITL）执行状态枚举。
 */
public enum ToolExecutionStatus {

    /** 命中高危策略，挂起等待人工审批确认。 */
    PENDING_APPROVAL,

    /** 人工审批已通过，准备恢复执行。 */
    APPROVED,

    /** 人工审批已拒绝或超时拒绝。 */
    REJECTED,

    /** 正在调用外部业务接口执行中。 */
    RUNNING,

    /** 外部业务接口执行成功（供后续幂等命中直接复用）。 */
    SUCCEEDED,

    /** 外部业务接口执行失败。 */
    FAILED
}
