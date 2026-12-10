package com.cudx.cloud.common.web;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Servlet 微服务全局统一异常处理器：确保所有错误均以标准 {@link R} 契约返回，不泄露内部堆栈。
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class CommonGlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(CommonGlobalExceptionHandler.class);

    /**
     * 处理业务异常并按其携带的业务码与 HTTP 状态码返回标准响应。
     *
     * @param ex 业务异常
     * @return 标准失败响应实体
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<R<Void>> handleBusiness(BusinessException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getHttpStatus());
        if (status == null) {
            status = HttpStatus.BAD_REQUEST;
        }
        return ResponseEntity.status(status).body(R.fail(ex.getCode(), ex.getMessage()));
    }

    /**
     * 处理 Spring {@link ResponseStatusException} 并转换为标准响应。
     *
     * @param ex HTTP 状态异常
     * @return 标准失败响应实体
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<R<Void>> handleResponseStatus(ResponseStatusException ex) {
        int code = ex.getStatusCode().value();
        String message = ex.getReason() != null && !ex.getReason().isBlank() ? ex.getReason() : ex.getMessage();
        return ResponseEntity.status(ex.getStatusCode()).body(R.fail(code, message));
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
                .orElse("请求参数校验失败");
        return ResponseEntity.badRequest().body(R.fail(400, message));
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
        String message = ex instanceof IllegalArgumentException ? ex.getMessage() : "请求参数格式不正确";
        return ResponseEntity.badRequest().body(R.fail(400, message));
    }

    /**
     * 兜底处理未捕获的系统异常并记录错误日志，避免向客户端泄露堆栈信息。
     *
     * @param ex 未预期异常
     * @return 500 失败响应实体
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> handleUnexpected(Exception ex) {
        log.error("Unhandled exception", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(R.fail(500, "服务内部异常，请稍后重试"));
    }
}
