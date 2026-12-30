package com.cudx.cloud.workflow.enums;

/**
 * 工作流事务性发件箱（Outbox）事件类型枚举。
 */
public enum WorkflowOutboxEventType {
    /** 受控外部动作确认生效后的本地业务回写事件 */
    ACTION_CONFIRMED_WRITEBACK,
    /** 流程发起时向控制面同步链路追踪启动记录事件 */
    TRACE_START_SYNC,
    /** 受控外部动作确认生效后向控制面补写外部回执号事件 */
    TRACE_RECEIPT_PATCH
}
