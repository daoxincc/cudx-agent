package com.cudx.cloud.auth.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 认证授权中心业务错误码枚举（对应 {@code cudx-auth-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum AuthErrorCode implements ErrorCode {

    CREDENTIALS_REQUIRED(400, "auth.login.credentials_required", "请输入用户名和密码"),
    DEMO_ACCOUNT_FORBIDDEN_IN_PROD(403, "auth.login.demo_account_forbidden_in_prod", "生产环境已禁止使用内置演示账号登录，请使用正式分配账号"),
    DEMO_PASSWORD_FORBIDDEN_IN_PROD(403, "auth.login.demo_password_forbidden_in_prod", "生产环境禁止使用默认演示密码登录，请先重置为高强度密码"),
    INVALID_CREDENTIALS(401, "auth.login.invalid_credentials", "用户名或密码错误"),
    ACCOUNT_DISABLED(403, "auth.account.disabled", "该账号已被禁用，请联系管理员"),
    USER_NOT_FOUND_OR_DELETED(401, "auth.user.not_found_or_deleted", "用户不存在或已删除"),
    NO_ACTIVE_ORG_ASSIGNMENT(403, "auth.org.no_active_assignment", "当前账号未分配有效组织任职或已被禁用"),
    TARGET_ORG_REQUIRED(400, "auth.org.target_required", "目标组织不能为空"),
    ORG_SWITCH_FORBIDDEN(403, "auth.org.switch_forbidden", "无权切换至未任职或已停用的组织"),
    NOT_LOGGED_IN(401, "auth.session.not_logged_in", "未登录"),
    INVALID_USER_IDENTITY(401, "auth.session.invalid_user_identity", "无效的用户身份"),
    REFRESH_TOKEN_MISSING(401, "auth.token.refresh_missing", "缺少刷新令牌"),
    REFRESH_TOKEN_INVALID(401, "auth.token.refresh_invalid", "刷新令牌无效或已过期，请重新登录"),
    // 当前客户端未启用此授权方式
    GRANT_NOT_ALLOWED(403, "auth.client.grant_not_allowed", "当前客户端未启用此授权方式"),
    CLIENT_NOT_FOUND_OR_DISABLED(401, "auth.client.not_found_or_disabled", "认证客户端不存在或已禁用"),
    DEFAULT_CLIENT_NOT_CONFIGURED(500, "auth.client.default_not_configured", "默认认证客户端未配置: {0}"),
    DEFAULT_CLIENT_NOT_FOUND(404, "auth.client.default_not_found", "未找到默认认证客户端配置：{0}"),
    // 暂时无法获取用户资料，请稍后重试
    PROFILE_UNAVAILABLE(503, "auth.user.profile_unavailable", "暂时无法获取用户资料，请稍后重试"),
    // 刷新令牌签发失败
    REFRESH_TOKEN_ISSUE_FAILED(500, "auth.token.refresh_issue_failed", "刷新令牌签发失败"),
    ACCESS_TOKEN_ISSUE_FAILED(500, "auth.token.issue_failed", "访问令牌签发失败"),
    // 请先完成人机验证
    CAPTCHA_REQUIRED(400, "auth.captcha.required", "请先完成人机验证"),
    // 人机验证未通过或已过期，请重新验证
    CAPTCHA_INVALID_OR_EXPIRED(400, "auth.captcha.invalid_or_expired", "人机验证未通过或已过期，请重新验证"),
    // 获取验证过于频繁，请稍后再试
    CAPTCHA_RATE_LIMITED(429, "auth.captcha.rate_limited", "获取验证过于频繁，请稍后再试"),
    // 安全验证服务暂不可用，请稍后重试
    CAPTCHA_SERVICE_UNAVAILABLE(503, "auth.captcha.service_unavailable", "安全验证服务暂不可用，请稍后重试");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    AuthErrorCode(int code, String messageCode, String defaultMessage) {
        this.code = code;
        this.messageCode = messageCode;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String messageCode() {
        return messageCode;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}
