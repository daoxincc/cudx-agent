package com.cudx.cloud.api.notify.enums;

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
    SECURITY
}
