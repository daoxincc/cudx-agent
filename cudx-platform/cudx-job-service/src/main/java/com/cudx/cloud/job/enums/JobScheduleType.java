package com.cudx.cloud.job.enums;

/**
 * 定时任务调度类型枚举。
 */
public enum JobScheduleType {
    /** Cron 表达式调度（支持 6 位 Spring Cron，东八区生效） */
    CRON,
    /** 固定频率调度（单位：秒） */
    FIX_RATE,
    /** 一次性定时触发（ISO-8601 或 yyyy-MM-dd HH:mm:ss） */
    ONCE
}
