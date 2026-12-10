package com.cudx.cloud.common.exception;

/**
 * 统一业务异常，携带明确业务错误码与对应的 HTTP 状态码。
 */
public class BusinessException extends RuntimeException {

    private final int code;
    private final int httpStatus;

    /**
     * 构造业务异常（当业务码位于 400-599 区间时自动作为 HTTP 状态码，否则默认 400）。
     *
     * @param code    业务错误码
     * @param message 错误提示信息
     */
    public BusinessException(int code, String message) {
        this(code, code >= 400 && code < 600 ? code : 400, message);
    }

    /**
     * 构造指定业务错误码与 HTTP 状态码的业务异常。
     *
     * @param code       业务错误码
     * @param httpStatus HTTP 响应状态码
     * @param message    错误提示信息
     */
    public BusinessException(int code, int httpStatus, String message) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
    }

    /** 获取业务错误码。 */
    public int getCode() {
        return code;
    }

    /** 获取对应的 HTTP 状态码。 */
    public int getHttpStatus() {
        return httpStatus;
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
