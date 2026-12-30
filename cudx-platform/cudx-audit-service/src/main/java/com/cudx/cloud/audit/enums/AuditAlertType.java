package com.cudx.cloud.audit.enums;

/**
 * 审计实时异常告警类型枚举。
 */
public enum AuditAlertType {

    /** 高频工具调用失败告警。 */
    TOOL_FAILURE_SPIKE,

    /** 单次会话 Token 消耗异常飙升告警。 */
    TOKEN_SPIKE,

    /** 安全护栏或连续越权拦截告警。 */
    GUARDRAIL_VIOLATION,

    /** 极高危操作意图或极高危工具调用告警。 */
    HIGH_RISK_INTENT,

    /** 登录防暴力破解告警。 */
    LOGIN_BRUTE_FORCE
}
