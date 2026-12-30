package com.cudx.cloud.workflow.enums;

/**
 * 工作流业务监听器调用日志执行状态枚举。
 */
public enum WorkflowListenerLogStatus {
    /** 监听器正在调用或结果待落盘确认（WAL 预写态） */
    IN_PROGRESS,
    /** 监听器调用成功 */
    SUCCESS,
    /** 监听器调用失败 */
    FAILED
}
