package com.cudx.cloud.gateway.handler;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.gateway.filter.SkyWalkingTraceIdGlobalFilter;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeoutException;

/**
 * WebFlux 网关全局统一异常处理器（优先级高于 Spring Boot 默认错误处理器）：
 * 统一捕获路由缺失、下游服务不可用、连接超时及未预期异常，封装为标准 {@link R} JSON 响应。
 */
@Slf4j
@Order(-2)
@Component
public class GatewayGlobalExceptionHandler implements ErrorWebExceptionHandler {

    private static final byte[] FALLBACK_ERROR_BODY =
            "{\"code\":500,\"message\":\"网关处理异常，请稍后重试\",\"data\":null}"
                    .getBytes(StandardCharsets.UTF_8);

    private final ObjectMapper objectMapper;

    /**
     * 构造网关全局异常处理器。
     *
     * @param objectMapper JSON 序列化器
     */
    public GatewayGlobalExceptionHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 处理网关链路中抛出的异常并输出标准 JSON 错误响应。
     *
     * @param exchange 当前请求交换上下文
     * @param ex       捕获到的异常
     * @return 异步写出完成信号
     */
    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.error(ex);
        }

        ErrorResolution resolution = resolveError(ex);
        logErrorWithTrace(exchange, resolution, ex);

        response.setStatusCode(resolution.httpStatus());
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] payload = serializeBody(resolution);
        DataBuffer buffer = response.bufferFactory().wrap(payload);
        return response.writeWith(Mono.just(buffer));
    }

    /**
     * 根据异常类型解析对应的 HTTP 状态码、业务错误码及脱敏提示文案。
     *
     * @param ex 捕获到的异常
     * @return 解析后的错误响应信息
     */
    private ErrorResolution resolveError(Throwable ex) {
        if (ex instanceof BusinessException bizEx) {
            HttpStatus status = HttpStatus.resolve(bizEx.getHttpStatus());
            return new ErrorResolution(
                    status != null ? status : HttpStatus.BAD_REQUEST,
                    bizEx.getCode(),
                    bizEx.getMessage()
            );
        }
        if (ex instanceof NotFoundException) {
            return new ErrorResolution(HttpStatus.SERVICE_UNAVAILABLE, 503, "目标微服务暂不可用，请稍后重试");
        }
        if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode statusCode = rse.getStatusCode();
            int code = statusCode.value();
            if (code == HttpStatus.NOT_FOUND.value()) {
                return new ErrorResolution(statusCode, 404, "请求路径不存在");
            }
            if (code == HttpStatus.SERVICE_UNAVAILABLE.value()) {
                return new ErrorResolution(statusCode, 503, "目标服务暂不可用，请稍后重试");
            }
            String msg = rse.getReason() != null && !rse.getReason().isBlank()
                    ? rse.getReason()
                    : "网关请求异常";
            return new ErrorResolution(statusCode, code, msg);
        }
        if (isDownstreamUnavailable(ex)) {
            return new ErrorResolution(HttpStatus.SERVICE_UNAVAILABLE, 503, "下游服务连接失败或响应超时，请稍后重试");
        }
        return new ErrorResolution(HttpStatus.INTERNAL_SERVER_ERROR, 500, "网关处理异常，请稍后重试");
    }

    /**
     * 判断异常链中是否包含下游连接失败或超时异常。
     *
     * @param ex 异常对象
     * @return 属于连接失败或超时返回 {@code true}
     */
    private boolean isDownstreamUnavailable(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof ConnectException || cursor instanceof TimeoutException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    /**
     * 将错误响应序列化为 UTF-8 JSON 字节数组。
     *
     * @param resolution 解析后的错误响应信息
     * @return JSON 字节数组
     */
    private byte[] serializeBody(ErrorResolution resolution) {
        try {
            return objectMapper.writeValueAsBytes(R.fail(resolution.code(), resolution.message()));
        } catch (Exception serializeEx) {
            log.warn("Failed to serialize gateway error response", serializeEx);
            return FALLBACK_ERROR_BODY;
        }
    }

    /**
     * 注入当前请求的 TraceId 到 MDC 后按严重级别记录异常日志。
     *
     * @param exchange   当前请求交换上下文
     * @param resolution 解析后的错误响应信息
     * @param ex         原始异常
     */
    private void logErrorWithTrace(ServerWebExchange exchange, ErrorResolution resolution, Throwable ex) {
        ServerHttpRequest request = exchange.getRequest();
        String traceId = exchange.getAttribute(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID);
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(CudxTraceIdConverter.MDC_TRACE_ID_KEY, traceId);
        }
        try {
            if (resolution.httpStatus().is5xxServerError()) {
                log.error("Gateway error: method={}, path={}, status={}, msg={}",
                        request.getMethod(), request.getURI().getPath(), resolution.code(), resolution.message(), ex);
            } else {
                log.warn("Gateway client error: method={}, path={}, status={}, msg={}",
                        request.getMethod(), request.getURI().getPath(), resolution.code(), resolution.message());
            }
        } finally {
            MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
        }
    }

    /**
     * 网关异常解析结果载体。
     *
     * @param httpStatus HTTP 状态码
     * @param code       业务错误码
     * @param message    脱敏后的错误提示
     */
    private record ErrorResolution(HttpStatusCode httpStatus, int code, String message) {}
}
