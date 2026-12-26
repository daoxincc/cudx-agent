package com.cudx.cloud.runtime.enums;

/**
 * Agent Trace Run 与 Span 的运行状态枚举。
 */
public enum TraceStatus {
    /** 运行中 */
    RUNNING,
    /** 执行成功 */
    SUCCESS,
    /** 执行失败 */
    ERROR,
    /** 已取消 */
    CANCELLED,
    /** 被安全护栏或策略拦截 */
    BLOCKED
}
