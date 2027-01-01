package com.cudx.cloud.gateway.handler;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.gateway.filter.SkyWalkingTraceIdGlobalFilter;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.net.ConnectException;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GatewayGlobalExceptionHandler} 网关异常映射与统一 JSON 响应单元测试。
 */
class GatewayGlobalExceptionHandlerTest {

    private final GatewayGlobalExceptionHandler handler = new GatewayGlobalExceptionHandler(new ObjectMapper());

    @Test
    void handle_mapsBusinessNotFoundStatusDownstreamAndUnexpectedExceptions() {
        assertHandled(BusinessException.badRequest("参数错误"), HttpStatus.BAD_REQUEST, "参数错误");
        assertHandled(new NotFoundException("no instance"), HttpStatus.SERVICE_UNAVAILABLE, "暂不可用");
        assertHandled(new ResponseStatusException(HttpStatus.NOT_FOUND), HttpStatus.NOT_FOUND, "请求路径不存在");
        assertHandled(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE), HttpStatus.SERVICE_UNAVAILABLE, "暂不可用");
        assertHandled(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "internal-route-detail"), HttpStatus.TOO_MANY_REQUESTS, "请求过于频繁");
        assertHandled(new RuntimeException("wrap", new ConnectException("refused")), HttpStatus.SERVICE_UNAVAILABLE, "连接失败");
        assertHandled(new TimeoutException("read timeout"), HttpStatus.SERVICE_UNAVAILABLE, "响应超时");
        assertHandled(new IllegalStateException("boom"), HttpStatus.INTERNAL_SERVER_ERROR, "服务处理异常");
    }

    private void assertHandled(Throwable ex, HttpStatus expectedStatus, String expectedSnippet) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/demo").build());
        exchange.getAttributes().put(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID, "trace-test-1");

        handler.handle(exchange, ex).block();

        assertEquals(expectedStatus, exchange.getResponse().getStatusCode());
        String body = exchange.getResponse().getBodyAsString().block();
        assertTrue(body != null && body.contains(expectedSnippet), "body=" + body);
    }
}
