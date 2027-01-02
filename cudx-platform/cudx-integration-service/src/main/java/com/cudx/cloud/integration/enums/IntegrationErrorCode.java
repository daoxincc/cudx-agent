package com.cudx.cloud.integration.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 外部业务系统集成服务业务错误码枚举（对应 {@code cudx-integration-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum IntegrationErrorCode implements ErrorCode {

    LOGIN_CONTEXT_MISSING(401, "integration.auth.login_context_missing", "未获取到登录上下文"),
    INTERNAL_TENANT_MISMATCH(403, "integration.internal.tenant_mismatch", "内部代理调用租户上下文不一致"),
    OAUTH2_CONFIG_INCOMPLETE(400, "integration.auth.oauth2_config_incomplete", "OAuth2 鉴权配置不完整（需填写 tokenUrl、clientId、clientSecret）"),
    OAUTH2_TOKEN_FETCH_HTTP_FAILED(502, "integration.auth.oauth2_token_fetch_http_failed", "获取外部系统访问令牌失败（HTTP {0}）"),
    OAUTH2_ACCESS_TOKEN_MISSING(502, "integration.auth.oauth2_access_token_missing", "OAuth2 Token 响应中缺少 access_token"),
    OAUTH2_TOKEN_FETCH_INTERRUPTED(499, "integration.auth.oauth2_token_fetch_interrupted", "获取外部系统访问令牌已中止"),
    OAUTH2_TOKEN_FETCH_FAILED(502, "integration.auth.oauth2_token_fetch_failed", "获取外部系统访问令牌失败，请检查鉴权配置与网络连通性"),
    SYSTEM_CIRCUIT_OPEN(503, "integration.guard.circuit_open", "外部系统「{0}」连续异常已触发熔断保护，请 {1} 秒后重试"),
    SYSTEM_RATE_LIMITED(429, "integration.guard.rate_limited", "外部系统「{0}」调用频率超出上限（{1} 次/分钟），请稍后重试"),
    REST_PATH_INVALID(400, "integration.rest.path_invalid", "接口路径不允许覆盖目标主机地址或包含非法路径字符"),
    REST_TARGET_HOST_MISMATCH(400, "integration.rest.target_host_mismatch", "最终请求目标与外部系统基础地址不一致，已拒绝执行"),
    SECRET_REENTRY_REQUIRED(400, "integration.secret.reentry_required", "当前连接配置无法沿用原凭据，请重新填写鉴权凭据"),
    SECRET_ENCRYPT_FAILED(500, "integration.secret.encrypt_failed", "鉴权凭证加密失败"),
    SYSTEM_CODE_EXISTS(400, "integration.system.code_exists", "外部系统编码已存在：{0}"),
    SYSTEM_CODE_OCCUPIED(400, "integration.system.code_occupied", "外部系统编码已被其他记录占用：{0}"),
    SYSTEM_HAS_ENDPOINTS(400, "integration.system.has_endpoints", "该外部系统下仍存在 {0} 个接口定义，请先删除对应接口"),
    SYSTEM_CODE_REQUIRED(400, "integration.system.code_required", "外部系统编码不能为空"),
    SYSTEM_NAME_REQUIRED(400, "integration.system.name_required", "外部系统名称不能为空"),
    SYSTEM_NOT_FOUND(404, "integration.system.not_found", "外部系统连接器不存在"),
    SYSTEM_DISABLED(400, "integration.system.disabled", "所属外部系统已停用：{0}"),
    ENDPOINT_CODE_EXISTS(400, "integration.endpoint.code_exists", "外部接口编码已存在：{0}"),
    ENDPOINT_CODE_OCCUPIED(400, "integration.endpoint.code_occupied", "外部接口编码已被其他记录占用：{0}"),
    ENDPOINT_CODE_REQUIRED(400, "integration.endpoint.code_required", "外部接口编码不能为空"),
    ENDPOINT_NOT_FOUND_BY_CODE(404, "integration.endpoint.not_found_by_code", "外部接口不存在：{0}"),
    ENDPOINT_DISABLED(400, "integration.endpoint.disabled", "外部接口已停用：{0}"),
    ENDPOINT_SYSTEM_REQUIRED(400, "integration.endpoint.system_required", "请选择所属外部系统"),
    ENDPOINT_FIELD_CODE_REQUIRED(400, "integration.endpoint.field_code_required", "接口编码不能为空"),
    ENDPOINT_FIELD_NAME_REQUIRED(400, "integration.endpoint.field_name_required", "接口名称不能为空"),
    ENDPOINT_NOT_FOUND(404, "integration.endpoint.not_found", "外部接口定义不存在"),
    INVOKE_LOG_NOT_FOUND(404, "integration.log.not_found", "调用日志不存在"),
    REPLAY_MASKED_PARAMS_FORBIDDEN(400, "integration.replay.masked_params_forbidden", "原调用日志中包含已脱敏的敏感参数，禁止直接重放；请在接口调试页补齐参数后重新调用"),
    REPLAY_LEGACY_UNKNOWN_MASK_FORBIDDEN(400, "integration.replay.legacy_unknown_mask_forbidden", "历史调用日志未记录参数脱敏状态，出于安全原因禁止直接重放；请在接口调试页核对参数后重新调用"),
    REPLAY_EXTRA_HEADERS_FORBIDDEN(400, "integration.replay.extra_headers_forbidden", "原调用包含未持久化的额外请求头（或历史日志状态未知），请在接口调试页补齐请求头后重新调用"),
    PROTOCOL_UNSUPPORTED(400, "integration.protocol.unsupported", "暂不支持的协议类型：{0}"),
    CONTROLLED_WRITE_DIRECT_FORBIDDEN(403, "integration.controlled_write.direct_forbidden", "受控写端点禁止通过调试、重放或普通内部通道直接调用，必须走受控审批动作执行入口"),
    CONTROLLED_WRITE_SECRET_MISSING(403, "integration.controlled_write.secret_missing", "受控写端点验签密钥未配置，已默认拒绝执行"),
    CONTROLLED_WRITE_HEADERS_MISSING(403, "integration.controlled_write.headers_missing", "缺少受控写动作执行凭据头，拒绝执行外部写入"),
    CONTROLLED_WRITE_EXPIRY_INVALID(403, "integration.controlled_write.expiry_invalid", "受控写动作执行凭据过期时间格式非法，拒绝执行外部写入"),
    CONTROLLED_WRITE_PARAMS_DIGEST_MISMATCH(403, "integration.controlled_write.params_digest_mismatch", "受控写动作参数摘要不匹配（参数可能被篡改），拒绝执行外部写入"),
    CONTROLLED_WRITE_TOKEN_INVALID(403, "integration.controlled_write.token_invalid", "受控写动作执行凭据验签失败或已过期，拒绝执行外部写入");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    IntegrationErrorCode(int code, String messageCode, String defaultMessage) {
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
