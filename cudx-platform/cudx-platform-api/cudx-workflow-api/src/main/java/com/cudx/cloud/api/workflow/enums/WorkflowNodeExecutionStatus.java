package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流节点执行记录状态枚举。
 */
public enum WorkflowNodeExecutionStatus {
    /** 节点正在执行中 */
    RUNNING,
    /** 等待人工审批或发起人重提 */
    WAITING,
    /** 等待受控外部动作执行确认与本地回写 */
    WAITING_ACTION,
    /** 并行汇聚网关等待其他上游分支到达 */
    WAITING_JOIN,
    /** 节点已正常完成 */
    COMPLETED,
    /** 节点执行失败 */
    FAILED,
    /** 节点审批被驳回退回 */
    RETURNED,
    /** 节点因流程终止、驳回或异常收敛被取消 */
    CANCELLED
}
