package com.cudx.cloud.api.audit.enums;

import java.util.Locale;

/**
 * 登录认证方式枚举。
 */
public enum LoginAuditMethod {

    /** 账号密码登录 */
    PASSWORD,

    /** 标准 OAuth2 授权登录 */
    OAUTH2;

    /**
     * 安全解析字符串为登录认证方式，无法识别时回退为 {@link #PASSWORD}。
     *
     * @param raw 原始字符串
     * @return 解析后的认证方式枚举
     */
    public static LoginAuditMethod fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return PASSWORD;
        }
        try {
            return LoginAuditMethod.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return PASSWORD;
        }
    }
}
