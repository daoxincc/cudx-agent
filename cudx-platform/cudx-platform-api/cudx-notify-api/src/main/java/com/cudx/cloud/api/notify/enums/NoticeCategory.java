package com.cudx.cloud.api.notify.enums;

import java.util.Locale;

/**
 * 站内信业务分类枚举。
 */
public enum NoticeCategory {

    /**
     * 系统公告与平台通知。
     */
    SYSTEM,

    /**
     * 审计风险与异常告警通知。
     */
    AUDIT_ALERT,

    /**
     * 人工介入审批（HITL）提醒。
     */
    APPROVAL,

    /**
     * Agent 异步任务完成通知。
     */
    AGENT_TASK,

    /**
     * 安全与账号变动提醒。
     */
    SECURITY;

    /**
     * 按名称安全解析业务分类，为空或非法时回退 {@link #SYSTEM}。
     *
     * @param raw 原始分类字符串
     * @return 解析后的业务分类枚举
     */
    public static NoticeCategory parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return SYSTEM;
        }
        for (NoticeCategory item : values()) {
            if (item.name().equals(raw.trim().toUpperCase(Locale.ROOT))) {
                return item;
            }
        }
        return SYSTEM;
    }
}
