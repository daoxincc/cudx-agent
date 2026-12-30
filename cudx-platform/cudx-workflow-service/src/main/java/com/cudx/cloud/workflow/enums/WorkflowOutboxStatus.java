package com.cudx.cloud.workflow.enums;

/**
 * 工作流事务性发件箱（Outbox）事件投递状态枚举。
 */
public enum WorkflowOutboxStatus {
    /** 待投递或等待下一次退避重试 */
    PENDING,
    /** 已成功投递并完成处理 */
    DONE,
    /** 重试次数耗尽或不可恢复失败 */
    FAILED
}
