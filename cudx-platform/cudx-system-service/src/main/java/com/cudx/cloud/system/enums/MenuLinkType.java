package com.cudx.cloud.system.enums;

import java.util.Locale;

/**
 * 系统菜单链接打开方式枚举。
 */
public enum MenuLinkType {

    /** 系统内部路由页面。 */
    INTERNAL,

    /** 系统内嵌 iframe 页面。 */
    IFRAME,

    /** 浏览器新窗口打开外部链接。 */
    EXTERNAL;

    /**
     * 解析菜单链接类型，空值或非法值默认返回 {@link #INTERNAL}。
     *
     * @param raw 原始链接类型字符串
     * @return 规范化后的菜单链接类型枚举
     */
    public static MenuLinkType parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return INTERNAL;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (IFRAME.name().equals(normalized)) {
            return IFRAME;
        }
        if (EXTERNAL.name().equals(normalized)) {
            return EXTERNAL;
        }
        return INTERNAL;
    }
}
