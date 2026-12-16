package com.cudx.cloud.job.enums;

/**
 * 定时任务错过触发（Misfire）补偿策略枚举。
 */
public enum JobMisfireStrategy {
    /** 忽略过期触发，直接按下一周期执行 */
    IGNORE,
    /** 立即补偿执行一次，再恢复正常周期 */
    FIRE_ONCE_NOW
}
