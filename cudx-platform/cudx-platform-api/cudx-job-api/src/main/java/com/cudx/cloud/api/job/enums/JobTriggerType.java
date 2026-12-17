package com.cudx.cloud.api.job.enums;

/**
 * 定时任务触发方式枚举。
 */
public enum JobTriggerType {

    /** 定时表达式或固定周期自动触发。 */
    CRON,

    /** 管理员手动触发一次。 */
    MANUAL,

    /** 失败或超时后的自动重试触发。 */
    RETRY
}
