package com.cudx.cloud.audit.util;

import java.util.Locale;

/**
 * 轻量级 User-Agent 解析工具（零外部依赖，识别常见浏览器与操作系统）。
 */
public final class UserAgentParser {

    private static final String UNKNOWN = "未知";

    private UserAgentParser() {
    }

    /**
     * 解析结果载体。
     *
     * @param browser 浏览器名称
     * @param os      操作系统名称
     */
    public record ClientInfo(String browser, String os) {
    }

    /**
     * 解析 HTTP {@code User-Agent} 请求头，提取浏览器与操作系统标识。
     *
     * @param userAgent 原始 User-Agent 字符串
     * @return 客户端环境信息
     */
    public static ClientInfo parse(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return new ClientInfo(UNKNOWN, UNKNOWN);
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        return new ClientInfo(resolveBrowser(ua), resolveOs(ua));
    }

    /**
     * 根据小写化的 User-Agent 文本识别客户端浏览器类型。
     *
     * @param ua 小写化的 User-Agent 文本
     * @return 浏览器名称
     */
    private static String resolveBrowser(String ua) {
        if (ua.contains("edg/") || ua.contains("edge/")) {
            return "Edge";
        }
        if (ua.contains("opr/") || ua.contains("opera")) {
            return "Opera";
        }
        if (ua.contains("micromessenger")) {
            return "WeChat";
        }
        if (ua.contains("chrome/") && !ua.contains("chromium")) {
            return "Chrome";
        }
        if (ua.contains("chromium")) {
            return "Chromium";
        }
        if (ua.contains("firefox/")) {
            return "Firefox";
        }
        if (ua.contains("safari/") && !ua.contains("chrome")) {
            return "Safari";
        }
        if (ua.contains("curl/")) {
            return "cURL";
        }
        if (ua.contains("postman")) {
            return "Postman";
        }
        if (ua.contains("apifox")) {
            return "Apifox";
        }
        return "其他";
    }

    /**
     * 根据小写化的 User-Agent 文本识别客户端操作系统类型。
     *
     * @param ua 小写化的 User-Agent 文本
     * @return 操作系统名称
     */
    private static String resolveOs(String ua) {
        if (ua.contains("windows nt 10") || ua.contains("windows nt 11")) {
            return "Windows";
        }
        if (ua.contains("windows")) {
            return "Windows";
        }
        if (ua.contains("iphone") || ua.contains("ipad") || ua.contains("ipod")) {
            return "iOS";
        }
        if (ua.contains("mac os x") || ua.contains("macintosh")) {
            return "macOS";
        }
        if (ua.contains("android")) {
            return "Android";
        }
        if (ua.contains("harmonyos")) {
            return "HarmonyOS";
        }
        if (ua.contains("linux")) {
            return "Linux";
        }
        return "其他";
    }
}
