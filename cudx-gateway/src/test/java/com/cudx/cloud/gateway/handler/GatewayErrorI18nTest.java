package com.cudx.cloud.gateway.handler;

import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.i18n.CudxI18nAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpHeaders;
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
}
