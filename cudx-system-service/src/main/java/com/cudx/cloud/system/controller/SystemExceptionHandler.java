package com.cudx.cloud.system.controller;

import com.cudx.cloud.common.api.R;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/**
 * 系统管理服务全局异常处理器，统一转换参数异常与 HTTP 状态异常为标准响应结构。
 */
@RestControllerAdvice
public class SystemExceptionHandler {

    /**
     * 处理非法参数异常，返回 400 错误响应。
     *
     * @param ex 非法参数异常
     * @return HTTP 400 失败响应
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<R<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(R.fail(400, ex.getMessage()));
    }

    /**
     * 处理带 HTTP 状态码的响应异常，透传原始状态码与错误信息。
     *
     * @param ex 响应状态异常
     * @return 对应状态码的失败响应
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<R<Void>> handleStatusException(ResponseStatusException ex) {
        int code = ex.getStatusCode().value();
        String msg = ex.getReason() != null ? ex.getReason() : ex.getMessage();
        return ResponseEntity.status(ex.getStatusCode())
                .body(R.fail(code, msg));
    }
}
