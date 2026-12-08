package com.cudx.agent.common.api;

/**
 * 平台统一 REST API 响应体封装。
 *
 * @param code    业务状态码（0 表示成功，非 0 表示异常）
 * @param message 提示或错误信息
 * @param data    业务响应数据
 * @param <T>     数据类型
 */
public record ApiResponse<T>(
        int code,
        String message,
        T data
) {
    /**
     * 构造带数据的成功响应。
     */
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "ok", data);
    }

    /**
     * 构造无数据的成功响应。
     */
    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(0, "ok", null);
    }

    /**
     * 构造失败响应。
     */
    public static <T> ApiResponse<T> fail(int code, String message) {
        return new ApiResponse<>(code, message, null);
    }
}
