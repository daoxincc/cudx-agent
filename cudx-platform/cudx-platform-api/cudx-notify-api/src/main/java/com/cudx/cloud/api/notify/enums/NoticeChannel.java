package com.cudx.cloud.api.notify.enums;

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
    WEBHOOK
}
