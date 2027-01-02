package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationAuthType;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ComponentVault 目标系统离线契约测试（基于 {@link RestProtocolAdapter} 与本地回环模拟 HTTP 服务）。 */
class ComponentVaultContractTest {

    private static final int HTTP_OK = 200;
    private static final int TIMEOUT_MS = 5_000;
    private static final String API_TOKEN_HEADER = "X-API-Token";
    private static final String CONTENT_TYPE_HEADER = "Content-Type";
    private static final String FAKE_TOKEN = "cv-offline-fake-token";
    private static final String COMPONENTS_PATH = "/api/components";
    private static final String TEST_DESC = "CUDX SIT 联调专用测试元器件，请勿用于采购、生产或 BOM。";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicReference<CapturedRequest> lastRequest = new AtomicReference<>();
    private final AtomicReference<String> nextReply = new AtomicReference<>();
    private RestProtocolAdapter adapter;
    private HttpServer mockServer;
    private IntSystemEntity system;

    /** 模拟服务捕获的出站 HTTP 请求快照。 */
    private record CapturedRequest(String method, URI uri, Headers headers, String body) {}

    /** 启动本地回环模拟服务并初始化 {@link RestProtocolAdapter}。 */
    @BeforeEach
    void setUp() throws IOException {
        IntegrationSecurityProperties props = new IntegrationSecurityProperties();
        props.setStrictExternalOnly(false);
        props.setMaxTimeoutMs(TIMEOUT_MS * 2);
        adapter = new RestProtocolAdapter(objectMapper, props);
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext(COMPONENTS_PATH, this::handleMockRequest);
        mockServer.start();
        system = new IntSystemEntity();
        system.setSystemCode("component_vault_offline_mock");
        system.setBaseUrl("http://127.0.0.1:" + mockServer.getAddress().getPort());
        system.setDefaultProtocol(IntegrationProtocol.REST.name());
        system.setAuthType(IntegrationAuthType.API_KEY.name());
        system.setTimeoutMs(TIMEOUT_MS);
    }

    /** 停止本地回环模拟服务并清理状态。 */
    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
            mockServer = null;
        }
        lastRequest.set(null);
        nextReply.set(null);
    }

    /** 验证 GET /api/components 分页映射、鉴权头透传与列表/字符串分页字段提取。 */
    @Test
    @DisplayName("GET /api/components 映射 page/page_size 并提取列表数组与字符串分页字段")
    void getComponents_mapsPaginationAndExtractsRecordsAndStringPageFields() {
        String reply = "{\"ok\":true,\"data\":{\"records\":["
                + "{\"id\":\"9001\",\"name\":\"CUDX-FAKE-RES-10K\",\"quantity\":120,\"min_quantity\":10,\"locations\":[]},"
                + "{\"id\":\"9002\",\"name\":\"CUDX-FAKE-CAP-100NF\",\"quantity\":50,\"min_quantity\":5,\"locations\":[]}"
                + "],\"current\":\"3\",\"size\":\"2\",\"total\":\"8\",\"pages\":\"4\"}}";
        ProtocolExecutionResult result = execute(false, Map.of("page", 3, "size", 2), reply);
        CapturedRequest captured = lastRequest.get();
        assertNotNull(captured);
        assertEquals("GET", captured.method());
        assertEquals(COMPONENTS_PATH, captured.uri().getPath());
        MultiValueMap<String, String> query = UriComponentsBuilder.fromUri(captured.uri()).build().getQueryParams();
        assertEquals(Set.of("page", "page_size"), query.keySet());
        assertEquals(List.of("3"), query.get("page"));
        assertEquals(List.of("2"), query.get("page_size"));
        assertEquals(FAKE_TOKEN, captured.headers().getFirst(API_TOKEN_HEADER));
        assertEquals("", captured.body());
        assertTrue(result.success());
        assertEquals(HTTP_OK, result.statusCode());
        List<?> records = assertInstanceOf(List.class, result.extractedData().get("records"));
        assertEquals(2, records.size());
        Map<?, ?> first = assertInstanceOf(Map.class, records.get(0));
        assertEquals("9001", assertInstanceOf(String.class, first.get("id")));
        assertEquals(120, first.get("quantity"));
        Map.of("current", "3", "size", "2", "total", "8", "pages", "4").forEach((k, v) ->
                assertEquals(v, assertInstanceOf(String.class, result.extractedData().get(k))));
    }

    /** 验证 POST /api/components 构建固定零库存无 BOM 请求体并提取字符串 id 与数值 quantity。 */
    @Test
    @DisplayName("POST /api/components 构建固定零库存无 BOM 专用测试件并提取结果")
    void createTestComponent_buildsFixedZeroStockPayloadWithoutBomAndExtractsResult() {
        String expectedName = "CUDX-SIT-TEST-FAKE-ACT-20260101-001";
        String reply = "{\"ok\":true,\"data\":{\"id\":\"9901\",\"name\":\"" + expectedName
                + "\",\"description\":\"" + TEST_DESC + "\",\"quantity\":0,\"min_quantity\":0,\"locations\":[]}}";
        // 传入额外参数以确认固定模板不透出 BOM 字段也不被覆写库存
        Map<String, Object> params = Map.of("actionId", "FAKE-ACT-20260101-001", "bom_id", "FAKE-BOM", "quantity", 999);
        assertCreateRequestAndResult(execute(true, params, reply), "9901", expectedName);
    }

    /** 验证 actionId 含 JSON 引号等特殊字符时安全转义且不注入 BOM 字段。 */
    @Test
    @DisplayName("POST /api/components 对 actionId 执行 JSON 转义防字段注入")
    void createTestComponent_escapesJsonCharactersInActionIdWithoutInjectingBomFields() {
        String hostileId = "FAKE-01\",\"bom_id\":\"FAKE-BOM-INJECT";
        String expectedName = "CUDX-SIT-TEST-" + hostileId;
        String reply = objectMapper.writeValueAsString(
                Map.of("ok", Boolean.TRUE, "data", Map.of("id", "9902", "name", expectedName, "quantity", 0)));
        assertCreateRequestAndResult(execute(true, Map.of("actionId", hostileId), reply), "9902", expectedName);
    }

    /** 验证列表查询返回 HTTP 200 且 ok=false 时必须判定失败。 */
    @Test
    @DisplayName("GET /api/components 返回 HTTP 200 且 ok=false 必失败")
    void getComponents_http200WithOkFalse_mustFail() {
        assertOkFalseFails(false, Map.of("page", 3, "size", 2));
    }

    /** 验证专用测试件创建返回 HTTP 200 且 ok=false 时必须判定失败。 */
    @Test
    @DisplayName("POST /api/components 返回 HTTP 200 且 ok=false 必失败")
    void createTestComponent_http200WithOkFalse_mustFail() {
        assertOkFalseFails(true, Map.of("actionId", "FAKE-ACT-DUP-001"));
    }

    /**
     * 校验创建请求的固定零库存无 BOM 契约以及响应提取结果。
     *
     * @param result       协议执行结果
     * @param expectedId   期望的外部字符串 ID
     * @param expectedName 期望的测试件名称
     */
    private void assertCreateRequestAndResult(ProtocolExecutionResult result, String expectedId, String expectedName) {
        CapturedRequest captured = lastRequest.get();
        assertNotNull(captured);
        assertEquals("POST", captured.method());
        assertEquals(COMPONENTS_PATH, captured.uri().getPath());
        assertEquals(FAKE_TOKEN, captured.headers().getFirst(API_TOKEN_HEADER));
        assertTrue(String.valueOf(captured.headers().getFirst(CONTENT_TYPE_HEADER)).contains("application/json"));
        Map<String, Object> payload = objectMapper.readValue(
                captured.body(), new TypeReference<LinkedHashMap<String, Object>>() {});
        assertEquals(Set.of("name", "description", "quantity", "min_quantity", "locations"), payload.keySet());
        assertEquals(expectedName, payload.get("name"));
        assertEquals(TEST_DESC, payload.get("description"));
        assertEquals(0, payload.get("quantity"));
        assertEquals(0, payload.get("min_quantity"));
        assertTrue(assertInstanceOf(List.class, payload.get("locations")).isEmpty());
        assertTrue(result.success());
        assertEquals(HTTP_OK, result.statusCode());
        assertEquals(expectedId, assertInstanceOf(String.class, result.extractedData().get("id")));
        assertEquals(expectedName, result.extractedData().get("name"));
        assertEquals(0, result.extractedData().get("quantity"));
    }

    /**
     * 断言指定接口收到 HTTP 200 且 {@code ok=false} 响应时判定失败。
     *
     * @param create 是否为创建接口
     * @param params 调用参数
     */
    private void assertOkFalseFails(boolean create, Map<String, Object> params) {
        ProtocolExecutionResult result = execute(create, params, "{\"ok\":false,\"error\":\"rejected\"}");
        assertFalse(result.success());
        assertEquals(HTTP_OK, result.statusCode());
        assertFalse(result.errorMessage().isBlank());
    }

    /**
     * 构造接口契约并通过 {@link RestProtocolAdapter} 执行一次离线请求。
     *
     * @param create    是否构造创建接口（{@code false} 构造列表查询接口）
     * @param params    业务参数
     * @param replyJson 模拟返回的 JSON 响应体
     * @return 协议执行结果
     */
    private ProtocolExecutionResult execute(boolean create, Map<String, Object> params, String replyJson) {
        nextReply.set(replyJson);
        IntEndpointEntity ep = new IntEndpointEntity();
        ep.setProtocol(IntegrationProtocol.REST.name());
        ep.setPath(COMPONENTS_PATH);
        ep.setSuccessRule("{\"path\":\"ok\",\"equals\":true}");
        ep.setTimeoutMs(TIMEOUT_MS);
        ep.setControlledWriteAction(create);
        ep.setEndpointCode(create ? "component_vault_test_create" : "component_vault_list");
        ep.setHttpMethod(create ? "POST" : "GET");
        if (create) {
            ep.setContentType("application/json");
            ep.setBodyTemplate("{\"name\":\"CUDX-SIT-TEST-{{actionId}}\",\"description\":\"" + TEST_DESC
                    + "\",\"quantity\":0,\"min_quantity\":0,\"locations\":[]}");
            ep.setExtractRules("{\"id\":\"data.id\",\"name\":\"data.name\",\"quantity\":\"data.quantity\"}");
        } else {
            ep.setQueryTemplate("{\"page\":\"{{page}}\",\"page_size\":\"{{size}}\"}");
            ep.setExtractRules("{\"records\":\"data.records\",\"current\":\"data.current\","
                    + "\"size\":\"data.size\",\"total\":\"data.total\",\"pages\":\"data.pages\"}");
        }
        AuthResolver.ResolvedAuth auth = new AuthResolver.ResolvedAuth(Map.of(API_TOKEN_HEADER, FAKE_TOKEN), Map.of());
        return adapter.execute(new ProtocolExecutionContext(system, ep, auth, params, Map.of()));
    }

    /**
     * 处理本地模拟请求：捕获请求快照并返回预设 JSON 响应。
     *
     * @param exchange HTTP 交换对象
     * @throws IOException 读写流异常时抛出
     */
    private void handleMockRequest(HttpExchange exchange) throws IOException {
        String body;
        try (InputStream in = exchange.getRequestBody()) {
            body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Headers copied = new Headers();
        copied.putAll(exchange.getRequestHeaders());
        lastRequest.set(new CapturedRequest(exchange.getRequestMethod(), exchange.getRequestURI(), copied, body));
        String reply = nextReply.get();
        byte[] bytes = (reply != null ? reply : "{\"ok\":false}").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(CONTENT_TYPE_HEADER, "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(reply != null ? HTTP_OK : 500, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
