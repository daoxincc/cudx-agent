package com.cudx.cloud.common.exception;

import java.text.MessageFormat;

/**
 * 统一业务异常，携带明确业务错误码与对应的 HTTP 状态码。
 */
public class BusinessException extends RuntimeException {

    private final int code;
    private final int httpStatus;
    private final String messageKey;
    private final Object[] messageArgs;

    /**
     * 构造业务异常（当业务码位于 400-599 区间时自动作为 HTTP 状态码，否则默认 400）。
     *
     * @param code    业务错误码
     * @param message 错误提示信息
     */
    public BusinessException(int code, String message) {
        this(code, code >= 400 && code < 600 ? code : 400, message, null, null);
    }

    /**
     * 构造指定业务错误码与 HTTP 状态码的业务异常。
     *
     * @param code       业务错误码
     * @param httpStatus HTTP 响应状态码
     * @param message    错误提示信息
     */
    public BusinessException(int code, int httpStatus, String message) {
        this(code, httpStatus, message, null, null);
    }

    /**
     * 构造支持国际化消息键的业务异常。
     *
     * @param code        业务错误码
     * @param httpStatus  HTTP 响应状态码
     * @param message     兜底默认提示信息
     * @param messageKey  国际化消息键（可选）
     * @param messageArgs 国际化插值参数（可选）
     */
    public BusinessException(int code, int httpStatus, String message, String messageKey, Object[] messageArgs) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
        this.messageKey = messageKey;
        this.messageArgs = messageArgs != null ? messageArgs.clone() : null;
    }

    /** 获取业务错误码。 */
    public int getCode() {
        return code;
    }

    /** 获取对应的 HTTP 状态码。 */
    public int getHttpStatus() {
        return httpStatus;
    }

    /** 获取国际化消息键（未指定时为 {@code null}）。 */
    public String getMessageKey() {
        return messageKey;
    }

    /**
     * 获取语义化错误码（与 {@link #getMessageKey()} 等价，用于写入响应体 {@code R.messageCode}）。
     *
     * @return 语义化错误码，未指定时为 {@code null}
     */
    public String getMessageCode() {
        return messageKey;
    }

    /** 获取国际化消息插值参数。 */
    public Object[] getMessageArgs() {
        return messageArgs != null ? messageArgs.clone() : null;
    }

    /**
     * 基于标准 {@link ErrorCode} 枚举构造支持国际化的业务异常（推荐）。
     *
     * @param errorCode 错误码枚举项
     * @param args      多语言消息插值参数（如 {@code {0}}、{@code {1}}）
     * @return 业务异常实例
     */
    public static BusinessException of(ErrorCode errorCode, Object... args) {
        if (errorCode == null) {
            return new BusinessException(
                    // 服务内部异常，请稍后重试
                    CommonErrorCode.INTERNAL.code(),
                    // 服务内部异常，请稍后重试
                    CommonErrorCode.INTERNAL.httpStatus(),
                    // 服务内部异常，请稍后重试
                    CommonErrorCode.INTERNAL.defaultMessage(),
                    // 服务内部异常，请稍后重试
                    CommonErrorCode.INTERNAL.messageCode(),
                    null);
        }
        Object[] effectiveArgs = args != null && args.length > 0 ? args : null;
        String fallback = formatDefaultMessage(errorCode.defaultMessage(), effectiveArgs);
        return new BusinessException(
                errorCode.code(),
                errorCode.httpStatus(),
                fallback,
                errorCode.messageCode(),
                effectiveArgs);
    }

    /**
     * 使用 {@link MessageFormat} 格式化兜底错误文案，模式非法时直接回退原串。
     *
     * @param pattern 文案模板
     * @param args    插值参数数组
     * @return 格式化后的文案
     */
    private static String formatDefaultMessage(String pattern, Object[] args) {
        if (pattern == null || args == null || args.length == 0) {
            return pattern;
        }
        try {
            return MessageFormat.format(pattern, args);
        } catch (IllegalArgumentException ex) {
            return pattern;
        }
    }

    /**
     * 按国际化消息键构造业务异常。
     *
     * @param code           业务错误码
     * @param messageKey     国际化消息键
     * @param defaultMessage 未命中消息键时的兜底文案
     * @param args           插值参数
     * @return 业务异常实例
     */
    public static BusinessException ofKey(int code, String messageKey, String defaultMessage, Object... args) {
        int status = code >= 400 && code < 600 ? code : 400;
        return new BusinessException(code, status, defaultMessage, messageKey, args);
    }

    /**
     * 构造带语义化错误码的 400 请求参数错误异常。
     *
     * @param messageCode    语义化错误码
     * @param defaultMessage 兜底默认文案
     * @param args           插值参数
     * @return 业务异常实例
     */
    public static BusinessException badRequestKey(String messageCode, String defaultMessage, Object... args) {
        return new BusinessException(400, 400, defaultMessage, messageCode, args);
    }

    /**
     * 构造带语义化错误码的 401 未认证异常。
     *
     * @param messageCode    语义化错误码
     * @param defaultMessage 兜底默认文案
     * @param args           插值参数
     * @return 业务异常实例
     */
    public static BusinessException unauthorizedKey(String messageCode, String defaultMessage, Object... args) {
        return new BusinessException(401, 401, defaultMessage, messageCode, args);
    }

    /**
     * 构造带语义化错误码的 403 无权限异常。
     *
     * @param messageCode    语义化错误码
     * @param defaultMessage 兜底默认文案
     * @param args           插值参数
     * @return 业务异常实例
     */
    public static BusinessException forbiddenKey(String messageCode, String defaultMessage, Object... args) {
        return new BusinessException(403, 403, defaultMessage, messageCode, args);
    }

    /**
     * 构造带语义化错误码的 404 资源不存在异常。
     *
     * @param messageCode    语义化错误码
     * @param defaultMessage 兜底默认文案
     * @param args           插值参数
     * @return 业务异常实例
     */
    public static BusinessException notFoundKey(String messageCode, String defaultMessage, Object... args) {
        return new BusinessException(404, 404, defaultMessage, messageCode, args);
    }

    /**
     * 构造 400 请求参数错误异常。
     *
     * @param message 错误提示信息
     * @return 业务异常实例
     */
    public static BusinessException badRequest(String message) {
        return new BusinessException(400, 400, message);
    }

    /**
     * 构造 401 未认证异常。
     *
     * @param message 错误提示信息
     * @return 业务异常实例
     */
    public static BusinessException unauthorized(String message) {
        return new BusinessException(401, 401, message);
    }

    /**
     * 构造 403 无权限异常。
     *
     * @param message 错误提示信息
     * @return 业务异常实例
     */
    public static BusinessException forbidden(String message) {
        return new BusinessException(403, 403, message);
    }

    /**
     * 构造 404 资源不存在异常。
     *
     * @param message 错误提示信息
     * @return 业务异常实例
     */
    public static BusinessException notFound(String message) {
        return new BusinessException(404, 404, message);
    }
}
