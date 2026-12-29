package com.cudx.cloud.notify.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 站内信通知中心业务错误码枚举（对应 {@code cudx-notify-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum NotifyErrorCode implements ErrorCode {

    TITLE_REQUIRED(400, "notify.message.title_required", "通知标题不能为空"),
    RECIPIENTS_REQUIRED(400, "notify.message.recipients_required", "通知接收人不能为空"),
    NO_ACTIVE_RECIPIENTS(400, "notify.message.no_active_recipients", "当前租户下暂无可接收通知的启用状态用户"),
    SELECT_AT_LEAST_ONE_RECIPIENT(400, "notify.message.select_at_least_one_recipient", "请至少选择一位接收用户"),
    SESSION_EXPIRED(401, "notify.auth.session_expired", "未登录或登录已失效");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    NotifyErrorCode(int code, String messageCode, String defaultMessage) {
        this.code = code;
        this.messageCode = messageCode;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String messageCode() {
        return messageCode;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}
