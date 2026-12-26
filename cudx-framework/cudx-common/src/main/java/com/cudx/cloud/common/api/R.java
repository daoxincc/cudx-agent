package com.cudx.cloud.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 平台统一 REST API 响应体封装。
 *
 * @param code        业务状态码（0 表示成功，非 0 表示异常）
 * @param messageCode 语义化错误码（如 {@code system.user.not_found}，成功时为 {@code null} 且不序列化输出）
 * @param message     面向终端用户的本地化提示或错误信息
 * @param data        业务响应数据
 * @param <T>         数据类型
 */
public record R<T>(
        int code,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        String messageCode,
        String message,
        T data
) {
    /**
     * 兼容旧版三参构造器（不携带 {@code messageCode}）。
     *
     * @param code    业务状态码
     * @param message 提示或错误信息
     * @param data    业务响应数据
     */
    public R(int code, String message, T data) {
        this(code, null, message, data);
    }

    /**
     * 构造带数据的成功响应。
     */
    public static <T> R<T> ok(T data) {
        return new R<>(0, null, "ok", data);
    }

    /**
     * 构造无数据的成功响应。
     */
    public static R<Void> ok() {
        return new R<>(0, null, "ok", null);
    }

    /**
     * 构造失败响应（不含语义化错误码，兼容历史调用）。
     */
    public static <T> R<T> fail(int code, String message) {
        return new R<>(code, null, message, null);
    }

    /**
     * 构造携带稳定语义化错误码的失败响应。
     *
     * @param code        数字业务状态码
     * @param messageCode 语义化错误码（同时作为 i18n 消息键）
     * @param message     本地化错误提示文案
     * @param <T>         数据类型
     * @return 标准失败响应
     */
    public static <T> R<T> fail(int code, String messageCode, String message) {
        return new R<>(code, messageCode, message, null);
    }
}
