package com.cudx.cloud.integration.enums;

import java.util.Locale;

/**
 * API Key 鉴权凭证携带位置枚举。
 */
public enum ApiKeyLocation {

    /** 通过 HTTP 请求头携带 API Key。 */
    HEADER,

    /** 通过 URL 查询参数携带 API Key。 */
    QUERY;

    /**
     * 安全解析 API Key 携带位置，未匹配或为空时回退为 {@link #HEADER}。
     *
     * @param raw 原始配置字符串
     * @return API Key 携带位置枚举
     */
    public static ApiKeyLocation parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return HEADER;
        }
        try {
            return ApiKeyLocation.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return HEADER;
        }
    }
}
