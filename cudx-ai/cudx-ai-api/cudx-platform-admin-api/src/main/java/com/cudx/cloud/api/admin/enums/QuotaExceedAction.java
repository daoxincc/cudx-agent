package com.cudx.cloud.api.admin.enums;

/**
 * AI Token 达到配额上限后的超额处理动作枚举。
 */
public enum QuotaExceedAction {

    /** 硬拦截：拒绝继续发起模型调用并返回超限提示 */
    BLOCK,

    /** 仅告警放行：记录超额告警但允许请求继续执行 */
    WARN
}
