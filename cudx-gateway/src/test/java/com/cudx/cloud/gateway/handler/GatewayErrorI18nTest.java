package com.cudx.cloud.gateway.handler;

import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.i18n.CudxI18nAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 网关全局异常处理器多语言与 {@code messageCode} 响应单测。
 */
class GatewayErrorI18nTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MessageSource messageSource = new CudxI18nAutoConfiguration().cudxMessageSource();
    private final GatewayGlobalExceptionHandler handler =
            new GatewayGlobalExceptionHandler(objectMapper, messageSource);

    @Test
    void shouldReturnEnglishMessageAndMessageCodeWhenAcceptLanguageIsEnUs() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/system/users")
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "en-US")
                        .build()
        );

        handler.handle(exchange, new NotFoundException("Unable to find instance")).block();

        String body = exchange.getResponse().getBodyAsString().block();
        JsonNode json = objectMapper.readTree(body);
        assertEquals(503, json.get("code").asInt());
        assertEquals(CommonErrorCode.GATEWAY_SERVICE_UNAVAILABLE.messageCode(), json.get("messageCode").asString());
        assertEquals("Target service is temporarily unavailable, please try again later", json.get("message").asString());
    }

    @Test
    void shouldReturnChineseMessageAndMessageCodeByDefault() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/system/users").build()
        );

        handler.handle(exchange, new NotFoundException("Unable to find instance")).block();

        String body = exchange.getResponse().getBodyAsString().block();
        JsonNode json = objectMapper.readTree(body);
        assertEquals(503, json.get("code").asInt());
        assertEquals(CommonErrorCode.GATEWAY_SERVICE_UNAVAILABLE.messageCode(), json.get("messageCode").asString());
        assertEquals("目标服务暂不可用，请稍后重试", json.get("message").asString());
    }

    /** 框架异常原因可能包含内部路由信息，客户端只接收与状态匹配的本地化文案。 */
    @Test
    void statusReasonsAreReplacedByLocalizedMessages() {
        assertStatusError(HttpStatus.FORBIDDEN, CommonErrorCode.FORBIDDEN.messageCode(),
                "You do not have permission to perform this action");
        assertStatusError(HttpStatus.BAD_GATEWAY, CommonErrorCode.GATEWAY_INTERNAL_ERROR.messageCode(),
                "Service processing error, please try again later");
        assertStatusError(HttpStatus.TOO_MANY_REQUESTS, CommonErrorCode.GATEWAY_TOO_MANY_REQUESTS.messageCode(),
                "Too many requests, please try again later");
    }

    /**
     * 核对框架状态异常响应。
     *
     * @param status 原始 HTTP 状态
     * @param key 预期国际化键
     * @param message 预期英文文案
     */
    private void assertStatusError(HttpStatus status, String key, String message) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/demo")
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en-US").build());
        handler.handle(exchange, new ResponseStatusException(status, "internal-route-detail")).block();
        var json = objectMapper.readTree(exchange.getResponse().getBodyAsString().block());
        assertEquals(status, exchange.getResponse().getStatusCode());
        assertEquals(status.value(), json.required("code").asInt());
        assertEquals(key, json.required("messageCode").asString());
        assertEquals(message, json.required("message").asString());
    }
}
