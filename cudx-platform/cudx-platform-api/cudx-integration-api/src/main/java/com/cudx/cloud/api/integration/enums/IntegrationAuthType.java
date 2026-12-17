package com.cudx.cloud.api.integration.enums;

/**
 * 外部系统连接器鉴权方式。
 */
public enum IntegrationAuthType {

    /** 无鉴权 */
    NONE,

    /** API Key（支持放在 Header 或 Query 参数） */
    API_KEY,

    /** 静态 Bearer Token */
    BEARER,

    /** HTTP Basic 用户名密码认证 */
    BASIC,

    /** OAuth2 Client Credentials（自动换取并缓存 Token） */
    OAUTH2_CLIENT;

    /**
     * 安全解析鉴权类型，未匹配时回退为 {@link #NONE}。
     *
     * @param raw 原始字符串
     * @return 鉴权类型枚举
     */
    public static IntegrationAuthType parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        try {
            return IntegrationAuthType.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return NONE;
        }
    }
}
