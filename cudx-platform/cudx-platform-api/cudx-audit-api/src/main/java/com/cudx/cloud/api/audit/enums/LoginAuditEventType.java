package com.cudx.cloud.api.audit.enums;

import java.util.Locale;

/**
 * 登录审计事件类型枚举。
 */
public enum LoginAuditEventType {

    /** 用户登录认证 */
    LOGIN,

    /** 用户主动退出登录 */
    LOGOUT,

    /** 切换当前激活组织身份 */
    SWITCH_ORG;

    /**
     * 安全解析字符串为登录审计事件类型，无法识别时回退为 {@link #LOGIN}。
     *
     * @param raw 原始字符串
     * @return 解析后的事件类型枚举
     */
    public static LoginAuditEventType fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return LOGIN;
        }
        try {
            return LoginAuditEventType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return LOGIN;
        }
    }
}
