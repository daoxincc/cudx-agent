package com.cudx.cloud.auth.config;

import com.cudx.cloud.auth.enums.LoginCaptchaMode;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 登录人机验证运行参数配置（前缀 {@code cudx.auth.captcha}）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "cudx.auth.captcha")
public class AuthCaptchaProperties {

    /** 默认人机验证模式（当数据库客户端策略为空时回退使用） */
    private LoginCaptchaMode defaultMode = LoginCaptchaMode.ALWAYS;

    /**
     * 可选环境强制覆盖模式（留空表示以数据库动态策略为准；
     * 仅建议在自动化测试或应急排障时通过环境变量设置为 {@code DISABLED} 或 {@code ALWAYS}）。
     */
    private String forceOverrideMode = "";

    /** 自适应模式默认连续失败触发阈值（次） */
    private int defaultFailThreshold = 3;

    /** 拼图挑战有效期（秒） */
    private long challengeTtlSeconds = 120L;

    /** 验证通过后一次性凭证有效期（秒） */
    private long tokenTtlSeconds = 60L;

    /** 滑块水平位置校验容差（像素） */
    private int tolerancePx = 6;

    /** 单 IP 每分钟获取拼图挑战上限 */
    private int rateLimitPerMinute = 30;

    /** 合法拖动最小时长（毫秒，过滤脚本瞬时提交） */
    private long minDurationMs = 150L;

    /** 合法拖动最大时长（毫秒） */
    private long maxDurationMs = 30_000L;

    /** 自适应模式登录失败统计窗口（秒） */
    private long failWindowSeconds = 900L;
}
