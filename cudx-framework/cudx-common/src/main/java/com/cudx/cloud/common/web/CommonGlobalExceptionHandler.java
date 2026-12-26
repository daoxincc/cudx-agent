package com.cudx.cloud.common.web;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.i18n.CudxLocaleSupport;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Servlet 微服务全局统一异常处理器：确保所有错误均以标准 {@link R} 契约返回，不泄露内部堆栈。
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class CommonGlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(CommonGlobalExceptionHandler.class);
    private final MessageSource messageSource;

    /** 无参默认构造器（供单元测试直接实例化）。 */
    public CommonGlobalExceptionHandler() {
        this.messageSource = null;
    }

    /** Spring 自动装配构造器，注入多语言消息源。 */
    @Autowired
    public CommonGlobalExceptionHandler(ObjectProvider<MessageSource> messageSourceProvider) {
        this.messageSource = messageSourceProvider != null ? messageSourceProvider.getIfAvailable() : null;
    }

    /**
     * 处理异步/SSE 长连接超时或客户端主动断开异常（如浏览器刷新、关闭标签页、SSE 超时重连），静默忽略避免刷屏。
     *
     * @param ex 异步请求超时或连接不可用异常
     */
    @ExceptionHandler({AsyncRequestTimeoutException.class, AsyncRequestNotUsableException.class})
    public void handleAsyncDisconnect(Exception ex) {
        log.debug("Async/SSE connection closed or timed out: {}", ex.getMessage());
    }

    /**
     * 处理业务异常并按其携带的业务码与 HTTP 状态码返回标准响应。
     *
     * @param ex       业务异常
     * @param response 当前 HTTP 响应
     * @return 标准失败响应实体（若已进入 SSE 流或响应已提交则返回 {@code null}）
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<R<Void>> handleBusiness(BusinessException ex, HttpServletResponse response) {
        HttpStatus status = HttpStatus.resolve(ex.getHttpStatus());
        if (status == null) {
            status = HttpStatus.BAD_REQUEST;
        }
        if (isEventStreamOrCommitted(response)) {
            if (!response.isCommitted()) {
                response.setStatus(status.value());
            }
            return null;
        }
        String resolvedMessage = ex.getMessageKey() != null && !ex.getMessageKey().isBlank()
                ? resolveMessage(ex.getMessageKey(), ex.getMessageArgs(), ex.getMessage())
                : ex.getMessage();
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(R.fail(ex.getCode(), resolvedMessage));
    }

    /**
     * 处理 Spring {@link ResponseStatusException} 并转换为标准响应。
     *
     * @param ex       HTTP 状态异常
     * @param response 当前 HTTP 响应
     * @return 标准失败响应实体（若已进入 SSE 流或响应已提交则返回 {@code null}）
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<R<Void>> handleResponseStatus(ResponseStatusException ex, HttpServletResponse response) {
        if (isEventStreamOrCommitted(response)) {
            if (!response.isCommitted()) {
                response.setStatus(ex.getStatusCode().value());
            }
            return null;
        }
        int code = ex.getStatusCode().value();
        String message = ex.getReason() != null && !ex.getReason().isBlank() ? ex.getReason() : ex.getMessage();
        return ResponseEntity.status(ex.getStatusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .body(R.fail(code, message));
    }

    /**
     * 处理请求体参数校验失败异常（返回首个字段校验错误）。
     *
     * @param ex 参数校验异常
     * @return 400 失败响应实体
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<R<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .orElseGet(() -> resolveMessage("common.error.validation_failed", null, "请求参数校验失败"));
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(R.fail(400, message));
    }

    /**
     * 处理非法参数、缺失参数、类型转换或 JSON 反序列化失败等客户端错误。
     *
     * @param ex 请求参数相关异常
     * @return 400 失败响应实体
     */
    @ExceptionHandler({
            IllegalArgumentException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<R<Void>> handleBadRequest(Exception ex) {
        String message = ex instanceof IllegalArgumentException
                ? ex.getMessage()
                : resolveMessage("common.error.bad_request", null, "请求参数格式不正确");
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(R.fail(400, message));
    }

    /**
     * 兜底处理未捕获的系统异常并记录错误日志，避免向客户端泄露堆栈信息。
     * <p>
     * 若当前请求已进入 {@code text/event-stream}（SSE）或响应已提交，不再尝试写入 JSON 响应体，
     * 避免触发 {@code HttpMessageNotWritableException}。
     *
     * @param ex       未预期异常
     * @param response 当前 HTTP 响应
     * @return 500 失败响应实体（SSE/已提交场景返回 {@code null}）
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> handleUnexpected(Exception ex, HttpServletResponse response) {
        if (isEventStreamOrCommitted(response)) {
            log.debug("SSE/committed response terminated with exception: {}", ex.getMessage());
            return null;
        }
        log.error("Unhandled exception", ex);
        String msg = resolveMessage("common.error.internal", null, "服务内部异常，请稍后重试");
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON)
                .body(R.fail(500, msg));
    }

    private String resolveMessage(String key, Object[] args, String defaultMessage) {
        if (messageSource == null || key == null || key.isBlank()) {
            return defaultMessage;
        }
        return messageSource.getMessage(key, args, defaultMessage, CudxLocaleSupport.currentLocale());
    }

    /**
     * 判断当前 HTTP 响应是否已提交或已预设为 SSE（{@code text/event-stream}）。
     *
     * @param response HTTP 响应对象
     * @return 若为 SSE 或已提交则返回 {@code true}
     */
    private boolean isEventStreamOrCommitted(HttpServletResponse response) {
        if (response == null) {
            return false;
        }
        if (response.isCommitted()) {
            return true;
        }
        String contentType = response.getContentType();
        return contentType != null && contentType.startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
    }
}
