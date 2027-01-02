package com.cudx.cloud.auth.enums;

import java.util.Locale;

/**
 * 登录人机验证触发模式枚举（对应平台数据字典 {@code auth_captcha_mode}）。
 */
public enum LoginCaptchaMode {

    /** 每次账号密码登录均强制要求完成人机验证 */
    ALWAYS,

    /** 自适应模式：同账号或同来源 IP 连续失败达到阈值后触发人机验证 */
    ADAPTIVE,

    /** 关闭登录人机验证（仅建议受控内网或自动化测试环境使用） */
    DISABLED;

    /**
     * 安全解析登录人机验证模式编码，非法或空值时回退至指定默认模式。
     *
     * @param raw      原始模式字符串
     * @param fallback 回退默认模式
     * @return 解析后的枚举值
     */
    public static LoginCaptchaMode fromCode(String raw, LoginCaptchaMode fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (LoginCaptchaMode mode : values()) {
            if (mode.name().equals(normalized)) {
                return mode;
            }
        }
        return fallback;
    }
}
