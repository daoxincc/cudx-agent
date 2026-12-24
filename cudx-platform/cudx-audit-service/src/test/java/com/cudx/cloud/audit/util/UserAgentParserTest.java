package com.cudx.cloud.audit.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link UserAgentParser} 浏览器与操作系统识别全分支单元测试。
 */
class UserAgentParserTest {

    @Test
    void parse_identifiesCommonBrowsersAndOperatingSystems() {
        assertEquals(new UserAgentParser.ClientInfo("未知", "未知"), UserAgentParser.parse(null));
        assertEquals(new UserAgentParser.ClientInfo("未知", "未知"), UserAgentParser.parse("  "));

        assertEquals(new UserAgentParser.ClientInfo("Edge", "Windows"),
                UserAgentParser.parse("Mozilla/5.0 (Windows NT 10.0) Edg/120.0"));
        assertEquals(new UserAgentParser.ClientInfo("Opera", "Windows"),
                UserAgentParser.parse("Mozilla/5.0 (Windows NT 6.1) OPR/105.0"));
        assertEquals(new UserAgentParser.ClientInfo("WeChat", "iOS"),
                UserAgentParser.parse("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0) MicroMessenger/8.0"));
        assertEquals(new UserAgentParser.ClientInfo("Chrome", "macOS"),
                UserAgentParser.parse("Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) Chrome/121.0 Safari/537.36"));
        assertEquals(new UserAgentParser.ClientInfo("Chromium", "Linux"),
                UserAgentParser.parse("Mozilla/5.0 (X11; Linux x86_64) Chromium/120.0"));
        assertEquals(new UserAgentParser.ClientInfo("Firefox", "Android"),
                UserAgentParser.parse("Mozilla/5.0 (Android 14; Mobile) Firefox/122.0"));
        assertEquals(new UserAgentParser.ClientInfo("Safari", "HarmonyOS"),
                UserAgentParser.parse("Mozilla/5.0 (HarmonyOS 4.0) Safari/605.1"));
        assertEquals(new UserAgentParser.ClientInfo("cURL", "其他"), UserAgentParser.parse("curl/8.5.0"));
        assertEquals(new UserAgentParser.ClientInfo("Postman", "其他"), UserAgentParser.parse("PostmanRuntime/7.36"));
        assertEquals(new UserAgentParser.ClientInfo("Apifox", "其他"), UserAgentParser.parse("Apifox/2.5"));
        assertEquals(new UserAgentParser.ClientInfo("其他", "其他"), UserAgentParser.parse("CustomClient/1.0"));
    }
}
