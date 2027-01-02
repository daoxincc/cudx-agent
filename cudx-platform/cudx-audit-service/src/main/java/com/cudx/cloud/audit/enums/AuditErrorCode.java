package com.cudx.cloud.audit.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 审计中心业务错误码枚举（对应 {@code cudx-audit-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum AuditErrorCode implements ErrorCode {

    ALERT_NOT_FOUND(404, "audit.alert.not_found", "告警记录不存在"),
    ALERT_INVALID_STATUS(400, "audit.alert.invalid_status", "无效的告警处理状态：{0}"),
    ARCHIVE_NOT_FOUND(404, "audit.archive.not_found", "归档记录不存在"),
    ARCHIVE_FILE_UNAVAILABLE(404, "audit.archive.file_unavailable", "归档文件不可用或尚未生成"),
    DATA_CHANGE_REQUIRED_FIELDS(400, "audit.data_change.required_fields", "数据变更审计缺少必填字段（bizModule / bizTable / action）"),
    AGENT_EVENT_REQUIRED_FIELDS(400, "audit.agent_event.required_fields", "Agent 审计事件缺少必填字段（stepType）"),
    SESSION_ID_REQUIRED(400, "audit.timeline.session_id_required", "sessionId 不能为空"),
    LOGIN_EVENT_REQUIRED(400, "audit.login_event.required", "登录审计事件请求不能为空");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    AuditErrorCode(int code, String messageCode, String defaultMessage) {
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
