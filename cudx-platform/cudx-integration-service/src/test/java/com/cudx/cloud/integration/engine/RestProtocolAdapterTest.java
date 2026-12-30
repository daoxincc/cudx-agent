package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 标准 HTTP REST 协议适配器单元测试。
 */
class RestProtocolAdapterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private RestProtocolAdapter adapter;
    private HttpServer mockServer;
    private String baseUrl;

    @BeforeEach
    void setUp() throws Exception {
        IntegrationSecurityProperties props = new IntegrationSecurityProperties();
        props.setStrictExternalOnly(false);
        props.setMaxTimeoutMs(10_000);
        adapter = new RestProtocolAdapter(objectMapper, props);

        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/api/orders/1001", exchange -> {
            String resp = "{\"code\":0,\"data\":{\"orderNo\":\"ORD-1001\",\"amount\":99.5}}";
            writeResponse(exchange, 200, "application/json", resp);
        });
        mockServer.createContext("/api/biz-fail", exchange -> {
            String resp = "{\"code\":5001,\"msg\":\"insufficient stock\"}";
            writeResponse(exchange, 200, "application/json", resp);
        });
        mockServer.createContext("/api/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1/other");
            writeResponse(exchange, 302, "text/plain", "redirect");
        });
        mockServer.createContext("/api/error500", exchange ->
                writeResponse(exchange, 500, "text/plain", "internal error"));
        mockServer.createContext("/api/plain", exchange ->
                writeResponse(exchange, 200, "text/plain", "OK"));
        mockServer.start();
        baseUrl = "http://127.0.0.1:" + mockServer.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    @Test
    @DisplayName("协议支持判定仅匹配 REST")
    void supports_onlyRest() {
        assertTrue(adapter.supports(IntegrationProtocol.REST));
        assertFalse(adapter.supports(IntegrationProtocol.SOAP_1_1));
    }

    @Test
    @DisplayName("REST POST 成功响应应完成模板渲染、业务成功规则判定与嵌套字段提取")
    void execute_successWithRuleAndExtract() {
        IntSystemEntity sys = buildSystem(baseUrl);
        IntEndpointEntity ep = new IntEndpointEntity();
        ep.setEndpointCode("order_create");
        ep.setHttpMethod("POST");
        ep.setPath("/api/orders/{{id}}");
        ep.setContentType("application/json");
        ep.setHeadersTemplate("{\"X-App\":\"{{app}}\"}");
        ep.setQueryTemplate("{\"env\":\"{{env}}\"}");
        ep.setBodyTemplate("{\"buyer\":\"{{buyer}}\"}");
        ep.setSuccessRule("{\"path\":\"code\",\"equals\":0}");
        ep.setExtractRules("{\"orderNo\":\"data.orderNo\",\"amount\":\"data.amount\"}");
        ep.setTimeoutMs(5000);

        ProtocolExecutionContext ctx = new ProtocolExecutionContext(
                sys, ep,
                new AuthResolver.ResolvedAuth(Map.of("Authorization", "Bearer tok"), Map.of("key", "v1")),
                Map.of("id", "1001", "app", "cudx", "env", "sit", "buyer", "Alice"),
                Map.of("X-Trace", "t-1")
        );

        ProtocolExecutionResult res = adapter.execute(ctx);
        assertTrue(res.success());
        assertEquals(200, res.statusCode());
        assertEquals("POST", res.httpMethod());
        assertTrue(res.requestUrl().contains("/api/orders/1001"));
        assertTrue(res.requestUrl().contains("env=sit"));
        assertTrue(res.requestUrl().contains("key=v1"));
        assertEquals("ORD-1001", res.extractedData().get("orderNo"));
        assertEquals(99.5, res.extractedData().get("amount"));
        assertEquals("", res.errorMessage());
    }

    @Test
    @DisplayName("业务成功规则未通过、HTTP 302 重定向、HTTP 500 及纯文本响应应正确分类处理")
    void execute_bizFailRedirectErrorAndPlainText() {
        IntSystemEntity sys = buildSystem(baseUrl);

        IntEndpointEntity bizFailEp = new IntEndpointEntity();
        bizFailEp.setEndpointCode("biz_fail");
        bizFailEp.setHttpMethod("GET");
        bizFailEp.setPath("api/biz-fail");
        bizFailEp.setSuccessRule("{\"path\":\"code\",\"equals\":0}");
        ProtocolExecutionResult bizFailRes = adapter.execute(new ProtocolExecutionContext(
                sys, bizFailEp, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertFalse(bizFailRes.success());
        assertEquals(200, bizFailRes.statusCode());
        assertTrue(bizFailRes.errorMessage().contains("业务成功判定未通过"));

        IntEndpointEntity redirectEp = new IntEndpointEntity();
        redirectEp.setEndpointCode("redirect_ep");
        redirectEp.setHttpMethod("GET");
        redirectEp.setPath("/api/redirect");
        ProtocolExecutionResult redirectRes = adapter.execute(new ProtocolExecutionContext(
                sys, redirectEp, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertFalse(redirectRes.success());
        assertEquals(302, redirectRes.statusCode());
        assertTrue(redirectRes.errorMessage().contains("重定向"));

        IntEndpointEntity errEp = new IntEndpointEntity();
        errEp.setEndpointCode("err_ep");
        errEp.setHttpMethod("GET");
        errEp.setPath("/api/error500");
        ProtocolExecutionResult errRes = adapter.execute(new ProtocolExecutionContext(
                sys, errEp, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertFalse(errRes.success());
        assertEquals(500, errRes.statusCode());
        assertTrue(errRes.errorMessage().contains("HTTP 500"));

        IntEndpointEntity plainEp = new IntEndpointEntity();
        plainEp.setEndpointCode("plain_ep");
        plainEp.setHttpMethod("POST");
        plainEp.setPath("/api/plain");
        plainEp.setContentType("text/plain");
        plainEp.setBodyTemplate("hello {{who}}");
        ProtocolExecutionResult plainRes = adapter.execute(new ProtocolExecutionContext(
                sys, plainEp, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of("who", "world"), Map.of()));
        assertTrue(plainRes.success());
        assertEquals("hello world", plainRes.requestBody());
        assertEquals("OK", plainRes.responseBody());
    }

    @Test
    @DisplayName("网络不可达时应返回失败结果而非抛出未捕获异常")
    void execute_networkUnreachable_returnsFailureResult() {
        IntSystemEntity sys = buildSystem("http://127.0.0.1:1");
        IntEndpointEntity ep = new IntEndpointEntity();
        ep.setEndpointCode("unreachable");
        ep.setPath("/ping");
        ep.setTimeoutMs(1000);

        ProtocolExecutionResult res = adapter.execute(new ProtocolExecutionContext(
                sys, ep, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertFalse(res.success());
        assertEquals(0, res.statusCode());
        assertTrue(res.errorMessage().contains("连接被拒绝或目标地址不可达"));
        assertFalse(res.errorMessage().contains("超时"));
    }

    private IntSystemEntity buildSystem(String url) {
        IntSystemEntity sys = new IntSystemEntity();
        sys.setBaseUrl(url);
        sys.setTimeoutMs(5000);
        return sys;
    }

    private void writeResponse(com.sun.net.httpserver.HttpExchange exchange, int status, String ct, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", ct);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
