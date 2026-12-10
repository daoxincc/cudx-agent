package com.cudx.cloud.common.audit;

/**
 * 审计操作主体类型。
 */
public enum AuditActorType {
    /** 人工用户 */
    USER,
    /** 智能体 Agent */
    AGENT,
    /** 系统定时任务 / 后台任务 */
    SYSTEM
}
