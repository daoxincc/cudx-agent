package com.cudx.cloud.api.notify.enums;

import java.util.Locale;

/**
 * 站内信紧急级别枚举。
 */
public enum NoticeLevel {

    /**
     * 普通提示。
     */
    INFO,

    /**
     * 重要告警。
     */
    WARNING,

    /**
     * 紧急需立即处理。
     */
    URGENT;

    /**
     * 按名称安全解析紧急级别，为空或非法时回退 {@link #INFO}。
     *
     * @param raw 原始级别字符串
     * @return 解析后的紧急级别枚举
     */
    public static NoticeLevel parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return INFO;
        }
        for (NoticeLevel item : values()) {
            if (item.name().equals(raw.trim().toUpperCase(Locale.ROOT))) {
                return item;
            }
        }
        return INFO;
    }
}
