package com.cudx.cloud.job.enums;

/**
 * 定时任务执行阻塞策略枚举。
 */
public enum JobBlockStrategy {
    /** 丢弃后续调度 */
    DISCARD_LATER,
    /** 单机串行排队执行 */
    SERIAL,
    /** 终止前序运行中任务并覆盖执行 */
    COVER_EARLY
}
