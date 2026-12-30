package com.cudx.cloud.gateway.handler;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.gateway.filter.SkyWalkingTraceIdGlobalFilter;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.context.MessageSource;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.net.ConnectException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

/**
 * WebFlux 网关全局统一异常处理器（优先级高于 Spring Boot 默认错误处理器）：
 * 统一捕获路由缺失、下游服务不可用、连接超时及未预期异常，按 {@code Accept-Language} 封装为标准 {@link R} JSON 响应（含 {@code messageCode}）。
 */
@Slf4j
@Order(-2)
@Component
public class GatewayGlobalExceptionHandler implements ErrorWebExceptionHandler {

    private final ObjectMapper objectMapper;
    private final MessageSource messageSource;

    /**
     * 构造网关全局异常处理器（供轻量单元测试直接实例化）。
     *
     * @param objectMapper JSON 序列化器
     */
    public GatewayGlobalExceptionHandler(ObjectMapper objectMapper) {
        this(objectMapper, (MessageSource) null);
    }

    /**
     * 构造带多语言消息源的网关全局异常处理器（供国际化单元测试实例化）。
     *
     * @param objectMapper  JSON 序列化器
     * @param messageSource 多语言消息源
     */
    public GatewayGlobalExceptionHandler(ObjectMapper objectMapper, MessageSource messageSource) {
        this.objectMapper = objectMapper;
        this.messageSource = messageSource;
    }

    /**
     * Spring 自动装配构造器。
     *
     * @param objectMapper          JSON 序列化器
     * @param messageSourceProvider 多语言消息源提供者
     */
    @Autowired
    public GatewayGlobalExceptionHandler(
            ObjectMapper objectMapper,
            ObjectProvider<MessageSource> messageSourceProvider) {
        this(objectMapper, messageSourceProvider != null ? messageSourceProvider.getIfAvailable() : null);
    }

    /**
     * 处理网关链路中抛出的异常并输出标准多语言 JSON 错误响应。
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

        Locale locale = GatewayErrorResponseHelper.resolveLocale(exchange);
        ErrorResolution resolution = resolveError(ex, locale);
        logErrorWithTrace(exchange, resolution, ex);

        return GatewayErrorResponseHelper.writeError(
                response,
                resolution.httpStatus(),
                R.fail(resolution.code(), resolution.messageCode(), resolution.message()),
                objectMapper);
    }

    /**
     * 根据异常类型与请求语言解析对应的 HTTP 状态码、业务错误码、语义化 {@code messageCode} 及本地化提示文案。
     *
     * @param ex     捕获到的异常
     * @param locale 请求区域
     * @return 解析后的错误响应信息
     */
    private ErrorResolution resolveError(Throwable ex, Locale locale) {
        if (ex instanceof BusinessException bizEx) {
            HttpStatus status = HttpStatus.resolve(bizEx.getHttpStatus());
            HttpStatus effectiveStatus = status != null ? status : HttpStatus.BAD_REQUEST;
            boolean hasCode = bizEx.getMessageCode() != null && !bizEx.getMessageCode().isBlank();
            String messageCode = hasCode ? bizEx.getMessageCode() : fallbackMessageCode(effectiveStatus.value());
            String message = hasCode
                    ? GatewayErrorResponseHelper.resolveMessage(
                            messageSource, bizEx.getMessageCode(), bizEx.getMessageArgs(), bizEx.getMessage(), locale)
                    : bizEx.getMessage();
            return new ErrorResolution(effectiveStatus, bizEx.getCode(), messageCode, message);
        }
        if (ex instanceof NotFoundException) {
            // 目标服务暂不可用，请稍后重试
            return fromCommonError(CommonErrorCode.GATEWAY_SERVICE_UNAVAILABLE, locale);
        }
        if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode statusCode = rse.getStatusCode();
            int code = statusCode.value();
            if (code == HttpStatus.NOT_FOUND.value()) {
                // 请求路径不存在
                return fromCommonError(CommonErrorCode.GATEWAY_ROUTE_NOT_FOUND, locale);
            }
            if (code == HttpStatus.SERVICE_UNAVAILABLE.value()) {
                // 目标服务暂不可用，请稍后重试
                return fromCommonError(CommonErrorCode.GATEWAY_SERVICE_UNAVAILABLE, locale);
            }
            String messageCode = fallbackMessageCode(code);
            String msg = rse.getReason() != null && !rse.getReason().isBlank()
                    ? rse.getReason()
                    : GatewayErrorResponseHelper.resolveMessage(
                            // 请求处理异常，请检查后重试
                            messageSource, CommonErrorCode.GATEWAY_REQUEST_ERROR, locale);
            return new ErrorResolution(statusCode, code, messageCode, msg);
        }
        if (isDownstreamUnavailable(ex)) {
            // 下游服务连接失败或响应超时，请稍后重试
            return fromCommonError(CommonErrorCode.GATEWAY_DOWNSTREAM_TIMEOUT, locale);
        }
        // 服务处理异常，请稍后重试
        return fromCommonError(CommonErrorCode.GATEWAY_INTERNAL_ERROR, locale);
    }

    /**
     * 根据公共错误码与当前请求区域构建网关错误解析结果。
     *
     * @param errorCode 公共错误码枚举
     * @param locale    请求区域
     * @return 错误解析结果
     */
    private ErrorResolution fromCommonError(CommonErrorCode errorCode, Locale locale) {
        HttpStatus status = HttpStatus.resolve(errorCode.httpStatus());
        String msg = GatewayErrorResponseHelper.resolveMessage(messageSource, errorCode, locale);
        return new ErrorResolution(
                status != null ? status : HttpStatus.INTERNAL_SERVER_ERROR,
                errorCode.code(),
                errorCode.messageCode(),
                msg);
    }

    /**
     * 按 HTTP 状态码映射兜底国际化错误码键。
     *
     * @param status HTTP 状态码
     * @return 公共错误码键
     */
    private String fallbackMessageCode(int status) {
        return switch (status) {
            // 未登录或会话已过期，请重新登录
            case 401 -> CommonErrorCode.UNAUTHORIZED.messageCode();
            // 无权执行该操作
            case 403 -> CommonErrorCode.FORBIDDEN.messageCode();
            // 请求路径不存在
            case 404 -> CommonErrorCode.GATEWAY_ROUTE_NOT_FOUND.messageCode();
            // 目标服务暂不可用，请稍后重试
            case 503 -> CommonErrorCode.GATEWAY_SERVICE_UNAVAILABLE.messageCode();
            default -> status >= 500
                    // 服务处理异常，请稍后重试
                    ? CommonErrorCode.GATEWAY_INTERNAL_ERROR.messageCode()
                    // 请求处理异常，请检查后重试
                    : CommonErrorCode.GATEWAY_REQUEST_ERROR.messageCode();
        };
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
                log.error("网关服务端异常：method={}，path={}，status={}，code={}，msg={}",
                        request.getMethod(), request.getURI().getPath(),
                        resolution.code(), resolution.messageCode(), resolution.message(), ex);
            } else {
                log.warn("网关客户端请求异常：method={}，path={}，status={}，code={}，msg={}",
                        request.getMethod(), request.getURI().getPath(),
                        resolution.code(), resolution.messageCode(), resolution.message());
            }
        } finally {
            MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
        }
    }

    /**
     * 网关异常解析结果载体。
     *
     * @param httpStatus  HTTP 状态码
     * @param code        业务错误码
     * @param messageCode 语义化错误码
     * @param message     脱敏后的本地化错误提示
     */
    private record ErrorResolution(HttpStatusCode httpStatus, int code, String messageCode, String message) {}
}
