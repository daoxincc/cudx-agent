package com.cudx.cloud.job.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 定时任务调度中心业务错误码枚举（对应 {@code cudx-job-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum JobErrorCode implements ErrorCode {

    INTERNAL_CALLBACK_TOKEN_INVALID(403, "job.internal.callback_token_invalid", "非法的定时任务内部回调令牌"),
    SCHEDULE_CONF_REQUIRED(400, "job.schedule.conf_required", "调度配置不能为空"),
    CRON_EXPRESSION_INVALID(400, "job.schedule.cron_invalid", "Cron 表达式格式无效：{0}"),
    FIX_RATE_MIN_INTERVAL(400, "job.schedule.fix_rate_min_interval", "固定频率间隔必须大于等于 1 秒"),
    FIX_RATE_INVALID_INTEGER(400, "job.schedule.fix_rate_invalid_integer", "固定频率间隔必须为正整数（秒）"),
    SCHEDULE_TYPE_UNSUPPORTED(400, "job.schedule.type_unsupported", "不支持的调度类型：{0}"),
    ONCE_TIME_INVALID(400, "job.schedule.once_time_invalid", "一次性调度时间格式无效，请使用 yyyy-MM-dd HH:mm:ss 或 ISO-8601 格式"),
    JOB_CODE_REQUIRED(400, "job.info.code_required", "任务编码不能为空"),
    JOB_NAME_REQUIRED(400, "job.info.name_required", "任务名称不能为空"),
    JOB_HANDLER_REQUIRED(400, "job.info.handler_required", "处理器名称或目标 URL 不能为空"),
    JOB_NOT_FOUND(404, "job.info.not_found", "定时任务不存在"),
    JOB_CODE_ALREADY_EXISTS(400, "job.info.code_already_exists", "任务编码已存在：{0}"),
    JOB_CODE_OCCUPIED(400, "job.info.code_occupied", "任务编码已被占用：{0}"),
    NO_FUTURE_TRIGGER_TIME(400, "job.info.no_future_trigger_time", "当前调度配置不存在未来可触发时间，无法启动"),
    REQUEST_PARAM_REQUIRED(400, "job.info.request_param_required", "请求参数不能为空"),
    EXECUTOR_TYPE_INVALID(400, "job.info.executor_type_invalid", "执行器类型无效"),
    ROUTE_STRATEGY_INVALID(400, "job.info.route_strategy_invalid", "路由策略无效"),
    BLOCK_STRATEGY_INVALID(400, "job.info.block_strategy_invalid", "阻塞策略无效"),
    MISFIRE_STRATEGY_INVALID(400, "job.info.misfire_strategy_invalid", "错过触发策略无效"),
    TIMEOUT_INVALID(400, "job.info.timeout_invalid", "执行超时时间必须在 5 至 86400 秒之间"),
    RETRY_COUNT_INVALID(400, "job.info.retry_count_invalid", "失败重试次数必须在 0 至 10 次之间"),
    TEXT_TOO_LONG(400, "job.info.text_too_long", "字段 {0} 长度不能超过 {1} 个字符"),
    TEXT_CONTAINS_NUL(400, "job.info.text_contains_nul", "字段 {0} 不能包含空字符"),
    STATUS_INVALID(400, "job.info.status_invalid", "任务启停状态无效"),
    BEAN_SERVICE_NAME_REQUIRED(400, "job.info.bean_service_name_required", "BEAN 模式下目标微服务名称不能为空"),
    HTTP_HANDLER_URL_INVALID(400, "job.info.http_handler_url_invalid", "HTTP 模式下处理器必须填写以 http:// 或 https:// 开头的目标 URL"),
    JOB_LOG_NOT_FOUND(404, "job.log.not_found", "任务执行日志不存在"),
    JOB_LOG_ACCESS_DENIED(403, "job.log.access_denied", "无权访问该任务执行日志");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    JobErrorCode(int code, String messageCode, String defaultMessage) {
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
