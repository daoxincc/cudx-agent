package com.cudx.cloud.gateway.handler;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.ErrorCode;
import com.cudx.cloud.common.i18n.CudxLocaleSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * WebFlux 网关多语言错误响应构建与写出辅助工具。
 * <p>
 * 根据入站请求头 {@code Accept-Language} 解析 {@link Locale}，从 {@link MessageSource} 获取本地化错误文案，
 * 并统一以 {@link R#fail(int, String, String)} 格式输出（携带稳定 {@code messageCode}）。
 */
@Slf4j
public final class GatewayErrorResponseHelper {

    private static final ObjectMapper FALLBACK_MAPPER = new ObjectMapper();

    /** 私有构造器，禁止外部实例化 */
    private GatewayErrorResponseHelper() {
    }

    /**
     * 解析当前网关请求的 {@link Locale}（默认回退简体中文）。
     *
     * @param exchange 当前请求交换上下文
     * @return 解析后的区域对象
     */
    public static Locale resolveLocale(ServerWebExchange exchange) {
        if (exchange == null || exchange.getRequest() == null) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        String acceptLanguage = exchange.getRequest().getHeaders().getFirst(HttpHeaders.ACCEPT_LANGUAGE);
        return CudxLocaleSupport.parseAcceptLanguage(acceptLanguage);
    }

    /**
     * 按 {@link ErrorCode} 与请求语言解析本地化提示文案。
     *
     * @param messageSource 多语言消息源（可为 {@code null}）
     * @param errorCode     标准错误码
     * @param locale        目标区域
     * @return 本地化文案
     */
    public static String resolveMessage(MessageSource messageSource, ErrorCode errorCode, Locale locale) {
        return resolveMessage(messageSource, errorCode.messageCode(), null, errorCode.defaultMessage(), locale);
    }

    /**
     * 按消息键与插值参数解析本地化提示文案。
     *
     * @param messageSource  多语言消息源（可为 {@code null}）
     * @param messageCode    语义化错误码
     * @param args           插值参数（可为 {@code null}）
     * @param defaultMessage 兜底默认文案
     * @param locale         目标区域
     * @return 本地化文案
     */
    public static String resolveMessage(
            MessageSource messageSource,
            String messageCode,
            Object[] args,
            String defaultMessage,
            Locale locale) {
        if (messageSource == null || messageCode == null || messageCode.isBlank()) {
            return defaultMessage;
        }
        Locale effectiveLocale = locale != null ? locale : Locale.SIMPLIFIED_CHINESE;
        return messageSource.getMessage(messageCode, args, defaultMessage, effectiveLocale);
    }

    /**
     * 向客户端写出指定 {@link ErrorCode} 对应的多语言 JSON 错误响应。
     *
     * @param exchange      当前请求交换上下文
     * @param errorCode     标准错误码
     * @param messageSource 多语言消息源（可为 {@code null}）
     * @param objectMapper  JSON 序列化器（可为 {@code null}）
     * @return 异步写出完成信号
     */
    public static Mono<Void> writeError(
            ServerWebExchange exchange,
            ErrorCode errorCode,
            MessageSource messageSource,
            ObjectMapper objectMapper) {
        Locale locale = resolveLocale(exchange);
        String message = resolveMessage(messageSource, errorCode, locale);
        HttpStatus status = HttpStatus.resolve(errorCode.httpStatus());
        return writeError(
                exchange.getResponse(),
                status != null ? status : HttpStatus.BAD_REQUEST,
                R.fail(errorCode.code(), errorCode.messageCode(), message),
                objectMapper);
    }

    /**
     * 将标准失败响应体序列化并写入 {@link ServerHttpResponse}。
     *
     * @param response     网关响应对象
     * @param status       HTTP 状态码
     * @param body         标准失败响应体
     * @param objectMapper JSON 序列化器（可为 {@code null}）
     * @return 异步写出完成信号
     */
    public static Mono<Void> writeError(
            ServerHttpResponse response,
            HttpStatusCode status,
            R<Void> body,
            ObjectMapper objectMapper) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] payload = serialize(body, objectMapper);
        DataBuffer buffer = response.bufferFactory().wrap(payload);
        return response.writeWith(Mono.just(buffer));
    }

    /**
     * 将统一错误响应对象序列化为 UTF-8 JSON 字节数组，序列化失败时回退安全兜底 JSON。
     *
     * @param body         标准失败响应体
     * @param objectMapper JSON 序列化器（为空时使用内置兜底映射器）
     * @return UTF-8 编码的 JSON 字节数组
     */
    private static byte[] serialize(R<Void> body, ObjectMapper objectMapper) {
        ObjectMapper mapper = objectMapper != null ? objectMapper : FALLBACK_MAPPER;
        try {
            return mapper.writeValueAsBytes(body);
        } catch (Exception ex) {
            log.warn("序列化网关错误响应体失败", ex);
            String fallback = "{\"code\":" + body.code()
                    + ",\"messageCode\":\"common.gateway.internal_error\""
                    + ",\"message\":\"Service error\",\"data\":null}";
            return fallback.getBytes(StandardCharsets.UTF_8);
        }
    }
}
