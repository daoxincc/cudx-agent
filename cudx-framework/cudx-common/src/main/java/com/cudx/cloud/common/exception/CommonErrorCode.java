package com.cudx.cloud.common.exception;

/**
 * 平台通用与基础设施层统一错误码枚举（对应 {@code i18n/cudx-common-messages_*.properties}）。
 */
public enum CommonErrorCode implements ErrorCode {

    // ===== 通用请求与系统错误 =====
    BAD_REQUEST(400, "common.error.bad_request", "请求参数格式不正确"),
    VALIDATION_FAILED(400, "common.error.validation_failed", "请求参数校验失败"),
    UNAUTHORIZED(401, "common.error.unauthorized", "未登录或会话已过期，请重新登录"),
    FORBIDDEN(403, "common.error.forbidden", "无权执行该操作"),
    NOT_FOUND(404, "common.error.not_found", "请求的资源不存在"),
    INTERNAL(500, "common.error.internal", "服务内部异常，请稍后重试"),

    // ===== 统一鉴权与身份上下文 =====
    AUTH_UNAUTHENTICATED(401, "common.auth.unauthenticated", "未登录或身份凭证无效，请重新登录"),
    AUTH_PERMISSION_DENIED(403, "common.auth.permission_denied", "权限不足：当前账号缺少所需操作权限"),
    AUTH_SESSION_EXPIRED(401, "common.auth.session_expired", "未登录或会话已失效"),
    AUTH_TENANT_MISSING(401, "common.auth.tenant_missing", "未登录或缺少租户上下文"),

    // ===== 数据权限校验 =====
    DATA_SCOPE_SELF_DENIED(403, "common.data_scope.self_denied", "无权操作其他人员或组织的数据"),
    DATA_SCOPE_ORG_DENIED(403, "common.data_scope.org_denied", "无权访问或操作当前激活组织权限范围之外的数据"),
    DATA_SCOPE_ACCESS_DENIED(403, "common.data_scope.access_denied", "无权访问或操作该数据"),
    DATA_SCOPE_CREATE_SELF_ONLY(403, "common.data_scope.create_self_only", "仅允许在当前激活组织下创建数据"),
    DATA_SCOPE_CREATE_ORG_DENIED(403, "common.data_scope.create_org_denied", "所选组织超出当前激活组织的数据权限范围"),

    // ===== URL 与出站安全校验 =====
    URL_REQUIRED(400, "common.url.required", "目标 URL 不能为空"),
    URL_INVALID_FORMAT(400, "common.url.invalid_format", "目标 URL 格式非法"),
    URL_SCHEME_NOT_ALLOWED(400, "common.url.scheme_not_allowed", "仅允许使用 http 或 https 协议"),
    URL_USERINFO_FORBIDDEN(400, "common.url.userinfo_forbidden", "目标 URL 不允许携带内嵌认证凭据"),
    URL_HOST_MISSING(400, "common.url.host_missing", "目标 URL 缺少有效主机名"),
    URL_PORT_INVALID(400, "common.url.port_invalid", "目标 URL 端口非法"),
    URL_LOCAL_OR_PRIVATE_FORBIDDEN(400, "common.url.local_or_private_forbidden", "禁止访问受限的内网或本地地址"),
    URL_METADATA_HOST_FORBIDDEN(400, "common.url.metadata_host_forbidden", "目标地址属于受禁用的云元数据域名"),
    URL_PRIVATE_OR_METADATA_FORBIDDEN(400, "common.url.private_or_metadata_forbidden", "禁止访问内网、回环或元数据地址"),
    URL_METADATA_OR_INVALID_SEGMENT(400, "common.url.metadata_or_invalid_segment", "目标地址属于受禁用的元数据或非法网段"),
    URL_HOST_UNRESOLVABLE(400, "common.url.host_unresolvable", "无法解析目标主机地址"),
    URL_HOST_UNRESOLVABLE_DETAIL(400, "common.url.host_unresolvable_detail", "无法解析目标主机地址: {0}"),
    OUTBOUND_REQUEST_REQUIRED(400, "common.outbound.request_required", "出站请求参数不能为空"),

    // ===== 网关统一拦截与路由异常 =====
    GATEWAY_INTERNAL_FORBIDDEN(403, "common.gateway.internal_forbidden", "禁止从外部直接访问内部服务接口"),
    GATEWAY_DECRYPT_FAILED(400, "common.gateway.decrypt_failed", "加密字段解密失败，请刷新页面后重试"),
    GATEWAY_ROUTE_NOT_FOUND(404, "common.gateway.route_not_found", "请求路径不存在"),
    GATEWAY_SERVICE_UNAVAILABLE(503, "common.gateway.service_unavailable", "目标服务暂不可用，请稍后重试"),
    GATEWAY_DOWNSTREAM_TIMEOUT(503, "common.gateway.downstream_timeout", "下游服务连接失败或响应超时，请稍后重试"),
    GATEWAY_TOO_MANY_REQUESTS(429, "common.gateway.too_many_requests", "请求过于频繁，请稍后重试"),
    GATEWAY_REQUEST_ERROR(400, "common.gateway.request_error", "请求处理异常，请检查后重试"),
    GATEWAY_INTERNAL_ERROR(500, "common.gateway.internal_error", "服务处理异常，请稍后重试");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    CommonErrorCode(int code, String messageCode, String defaultMessage) {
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
