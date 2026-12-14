package com.cudx.cloud.file.enums;

import java.util.Locale;

/**
 * 对象存储文件访问级别枚举。
 */
public enum FileAccessLevel {

    /** 私有访问（需鉴权后下载或签发临时预签名 URL）。 */
    PRIVATE,

    /** 公开可读（支持免登录通过公开预览端点访问）。 */
    PUBLIC;

    /**
     * 解析访问级别字符串，为空或非 {@code PUBLIC} 时默认返回 {@link #PRIVATE}。
     *
     * @param raw 原始访问级别字符串
     * @return 解析后的访问级别枚举
     */
    public static FileAccessLevel parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return PRIVATE;
        }
        return PUBLIC.name().equalsIgnoreCase(raw.trim().toUpperCase(Locale.ROOT)) ? PUBLIC : PRIVATE;
    }
}
