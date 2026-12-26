package com.cudx.cloud.common.exception;

/**
 * 统一业务错误码契约接口。
 * <p>
 * 各微服务通过自身枚举实现本接口（如 {@code CommonErrorCode}、{@code SystemErrorCode}），
 * 将数字状态码、稳定语义化 {@code messageCode}（同时作为 i18n 消息键）与默认中文文案绑定为单一事实源，
 * 避免散落硬编码错误文案。
 */
public interface ErrorCode {

    /**
     * 获取业务错误码（通常与 HTTP 状态码一致，或为模块业务码）。
     *
     * @return 数字业务错误码
     */
    int code();

    /**
     * 获取对应的 HTTP 响应状态码（默认当 {@link #code()} 位于 400–599 区间时直接复用，否则回退 400）。
     *
     * @return HTTP 状态码
     */
    default int httpStatus() {
        int c = code();
        return c >= 400 && c < 600 ? c : 400;
    }

    /**
     * 获取稳定语义化错误标识（格式：{@code <module>.<domain>.<reason>}），
     * 同时作为响应体 {@code R.messageCode} 与多语言 {@code MessageSource} 的消息键。
     *
     * @return 语义化错误码
     */
    String messageCode();

    /**
     * 获取未命中多语言资源时的兜底文案（通常为简体中文）。
     *
     * @return 兜底错误文案
     */
    String defaultMessage();
}
