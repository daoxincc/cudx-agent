package com.cudx.cloud.api.job.enums;

import java.util.Locale;

/**
 * 定时任务执行阻塞策略枚举。
 */
public enum JobBlockStrategy {

    /** 丢弃后续调度。 */
    DISCARD_LATER,

    /** 单机串行排队执行。 */
    SERIAL,

    /** 终止前序运行中任务并覆盖执行。 */
    COVER_EARLY;

    /**
     * 安全解析阻塞策略，为空或非法时默认返回 {@link #DISCARD_LATER}。
     *
     * @param raw 原始阻塞策略字符串
     * @return 解析后的阻塞策略枚举
     */
    public static JobBlockStrategy parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return DISCARD_LATER;
        }
        for (JobBlockStrategy item : values()) {
            if (item.name().equals(raw.trim().toUpperCase(Locale.ROOT))) {
                return item;
            }
        }
        return DISCARD_LATER;
    }
}
