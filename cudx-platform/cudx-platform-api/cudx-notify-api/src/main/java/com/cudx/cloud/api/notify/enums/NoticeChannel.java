package com.cudx.cloud.api.notify.enums;

import java.util.Locale;

/**
 * 通知触达渠道枚举（当前默认站内信，预留邮件/Webhook 等多渠道扩展位）。
 */
public enum NoticeChannel {

    /**
     * 平台站内信。
     */
    INBOX,

    /**
     * 电子邮件（预留扩展）。
     */
    EMAIL,

    /**
     * 外部 Webhook / IM 机器人（预留扩展）。
     */
    WEBHOOK;

    /**
     * 按名称安全解析触达渠道，为空或非法时回退 {@link #INBOX}。
     *
     * @param raw 原始渠道字符串
     * @return 解析后的触达渠道枚举
     */
    public static NoticeChannel parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return INBOX;
        }
        for (NoticeChannel item : values()) {
            if (item.name().equals(raw.trim().toUpperCase(Locale.ROOT))) {
                return item;
            }
        }
        return INBOX;
    }
}
