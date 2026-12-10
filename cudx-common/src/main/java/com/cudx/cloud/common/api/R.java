package com.cudx.cloud.common.api;

/**
 * 平台统一 REST API 响应体封装。
 *
 * @param code    业务状态码（0 表示成功，非 0 表示异常）
 * @param message 提示或错误信息
 * @param data    业务响应数据
 * @param <T>     数据类型
 */
public record R<T>(
        int code,
        String message,
        T data
) {
    /**
     * 构造带数据的成功响应。
     */
    public static <T> R<T> ok(T data) {
        return new R<>(0, "ok", data);
    }

    /**
     * 构造无数据的成功响应。
     */
    public static R<Void> ok() {
        return new R<>(0, "ok", null);
    }

    /**
     * 构造失败响应。
     */
    public static <T> R<T> fail(int code, String message) {
        return new R<>(code, message, null);
    }
}
