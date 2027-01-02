package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationAuthType;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.security.UserContextHolder;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ComponentVault 目标系统离线契约测试（基于 {@link RestProtocolAdapter} 与本地回环模拟 HTTP 服务）。 */
class ComponentVaultContractTest {

    private static final Logger log = LoggerFactory.getLogger(ComponentVaultContractTest.class);

    private static final int HTTP_OK = 200;
    private static final int HTTP_INTERNAL_ERROR = 500;
    private static final int HTTP_NO_RESPONSE = 0;
    private static final int TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 1_000;
    private static final long LATCH_WAIT_SECONDS = 10L;
    private static final String API_TOKEN_HEADER = "X-API-Token";
    private static final String CONTENT_TYPE_HEADER = "Content-Type";
    private static final String FAKE_TOKEN = "cv-offline-fake-token";
    private static final String COMPONENTS_PATH = "/api/components";
    private static final String TEST_DESC = "CUDX SIT 联调专用测试元器件，请勿用于采购、生产或 BOM。";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicReference<CapturedRequest> lastRequest = new AtomicReference<>();
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicReference<String> nextReply = new AtomicReference<>();
    private final AtomicReference<MockFaultMode> faultMode = new AtomicReference<>(MockFaultMode.NORMAL);
    private final AtomicReference<HangControl> hangControl = new AtomicReference<>();
    private RestProtocolAdapter adapter;
    private ExecutorService serverExecutor;
    private HttpServer mockServer;
    private IntSystemEntity system;

    /** 模拟服务捕获的出站 HTTP 请求快照。 */
    private record CapturedRequest(String method, URI uri, Headers headers, String body) {}

    /** 本地模拟服务端的故障注入模式。 */
    private enum MockFaultMode {
        /** 正常返回预设 JSON 响应。 */
        NORMAL,
        /** 完整读取请求体后直接断开连接且不返回任何响应。 */
        DROP_WITHOUT_RESPONSE,
        /** 完整读取请求体后阻塞至测试线程显式释放，用于触发客户端读超时。 */
        HANG_UNTIL_RELEASED
    }

    /** 阻塞故障注入所需的同步栅栏集合（避免固定 sleep 并确保服务端线程完全退出）。 */
    private record HangControl(
            CountDownLatch releaseHang,
            CountDownLatch handlerFinished
    ) {}

    /** 启动本地回环模拟服务并初始化 {@link RestProtocolAdapter}。 */
    @BeforeEach
    void setUp() throws IOException {
        IntegrationSecurityProperties props = new IntegrationSecurityProperties();
        props.setStrictExternalOnly(false);
        props.setMaxTimeoutMs(TIMEOUT_MS * 2);
        adapter = new RestProtocolAdapter(objectMapper, props);
        requestCount.set(0);
        lastRequest.set(null);
        nextReply.set(null);
        faultMode.set(MockFaultMode.NORMAL);
        hangControl.set(null);
        serverExecutor = UserContextHolder.wrapExecutor(Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("cv-mock-http-", 0).factory()));
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.setExecutor(serverExecutor);
        mockServer.createContext(COMPONENTS_PATH, this::handleMockRequest);
        mockServer.start();
        system = new IntSystemEntity();
        system.setSystemCode("component_vault_offline_mock");
        system.setBaseUrl("http://127.0.0.1:" + mockServer.getAddress().getPort());
        system.setDefaultProtocol(IntegrationProtocol.REST.name());
        system.setAuthType(IntegrationAuthType.API_KEY.name());
        system.setTimeoutMs(TIMEOUT_MS);
    }

    /** 停止本地回环模拟服务、关闭虚拟线程执行器并清理状态。 */
    @AfterEach
    void tearDown() throws InterruptedException {
        // 优先唤醒可能仍处于阻塞状态的模拟服务端处理线程，防止停机挂起
        HangControl pendingHang = hangControl.getAndSet(null);
        if (pendingHang != null) {
            pendingHang.releaseHang().countDown();
        }
        if (mockServer != null) {
            mockServer.stop(0);
            mockServer = null;
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            boolean terminated = serverExecutor.awaitTermination(LATCH_WAIT_SECONDS, TimeUnit.SECONDS);
            serverExecutor = null;
            assertTrue(terminated, "模拟 HTTP 服务端执行器未在预期时间内终止");
        }
        faultMode.set(MockFaultMode.NORMAL);
        requestCount.set(0);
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

    /** 验证创建元器件时服务端完整收到 POST 后断开无响应：请求仅发送 1 次、请求合法、判失败且归类为通信异常。 */
    @Test
    @DisplayName("POST /api/components 服务端完整收包后断开无响应应判失败且不重试")
    void createTestComponent_serverClosesAfterReceivingPost_failsAsTransportDisconnectWithoutRetry() {
        String actionId = "FAKE-ACT-DROP-001";
        String expectedName = "CUDX-SIT-TEST-" + actionId;
        Map<String, Object> params = Map.of("actionId", actionId, "bom_id", "FAKE-BOM", "quantity", 999);
        faultMode.set(MockFaultMode.DROP_WITHOUT_RESPONSE);

        ProtocolExecutionResult result = executeCreate(params, TIMEOUT_MS);

        assertEquals(1, requestCount.get());
        assertCreateRequest(expectedName);
        assertFalse(result.success());
        assertEquals(HTTP_NO_RESPONSE, result.statusCode());
        assertEquals("", result.responseBody());
        assertTrue(result.extractedData().isEmpty());
        assertTrue(result.errorMessage().contains("通信异常"));
        assertFalse(result.errorMessage().contains("超时"));
        assertFalse(result.errorMessage().contains("连接被拒绝"));
    }

    /** 验证创建元器件时服务端完整收到 POST 后阻塞至读超时：请求仅发送 1 次、请求合法、判失败且归类为响应超时。 */
    @Test
    @DisplayName("POST /api/components 服务端收包后阻塞至读超时应判超时失败且不重试")
    void createTestComponent_serverHangsUntilReadTimeout_failsAsResponseTimeoutWithoutRetry()
            throws InterruptedException {
        String actionId = "FAKE-ACT-TIMEOUT-001";
        String expectedName = "CUDX-SIT-TEST-" + actionId;
        Map<String, Object> params = Map.of("actionId", actionId, "bom_id", "FAKE-BOM", "quantity", 999);
        HangControl control = new HangControl(new CountDownLatch(1), new CountDownLatch(1));
        hangControl.set(control);
        faultMode.set(MockFaultMode.HANG_UNTIL_RELEASED);

        ProtocolExecutionResult result;
        try {
            result = executeCreate(params, READ_TIMEOUT_MS);
            assertEquals(1, requestCount.get(),
                    "模拟服务端应在超时前完整捕获 POST 请求");
        } finally {
            control.releaseHang().countDown();
        }
        assertTrue(control.handlerFinished().await(LATCH_WAIT_SECONDS, TimeUnit.SECONDS),
                "释放阻塞后模拟服务端处理线程应及时退出");

        assertEquals(1, requestCount.get());
        assertCreateRequest(expectedName);
        assertFalse(result.success());
        assertEquals(HTTP_NO_RESPONSE, result.statusCode());
        assertEquals("", result.responseBody());
        assertTrue(result.extractedData().isEmpty());
        assertTrue(result.errorMessage().contains("响应超时"));
        assertFalse(result.errorMessage().contains("通信异常"));
        assertFalse(result.errorMessage().contains("连接被拒绝"));
    }

    /**
     * 校验创建请求的固定零库存无 BOM 契约以及响应提取结果。
     *
     * @param result       协议执行结果
     * @param expectedId   期望的外部字符串 ID
     * @param expectedName 期望的测试件名称
     */
    private void assertCreateRequestAndResult(ProtocolExecutionResult result, String expectedId, String expectedName) {
        assertCreateRequest(expectedName);
        assertTrue(result.success());
        assertEquals(HTTP_OK, result.statusCode());
        assertEquals(expectedId, assertInstanceOf(String.class, result.extractedData().get("id")));
        assertEquals(expectedName, result.extractedData().get("name"));
        assertEquals(0, result.extractedData().get("quantity"));
    }

    /**
     * 校验出站创建元器件 POST 请求的方法、路径、假凭据请求头与固定零库存无 BOM 请求体。
     *
     * @param expectedName 期望的测试件名称
     */
    private void assertCreateRequest(String expectedName) {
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
        return executeEndpoint(buildEndpoint(create, TIMEOUT_MS), params);
    }

    /**
     * 使用指定超时时间执行一次创建元器件离线请求（供故障注入用例复用）。
     *
     * @param params    业务参数
     * @param timeoutMs 本次请求的接口级超时毫秒数
     * @return 协议执行结果
     */
    private ProtocolExecutionResult executeCreate(Map<String, Object> params, int timeoutMs) {
        nextReply.set(null);
        return executeEndpoint(buildEndpoint(true, timeoutMs), params);
    }

    /**
     * 按测试契约构造列表查询或专用测试件创建接口定义。
     *
     * @param create    是否构造创建接口（{@code false} 构造列表查询接口）
     * @param timeoutMs 接口级超时毫秒数
     * @return 接口实体定义
     */
    private IntEndpointEntity buildEndpoint(boolean create, int timeoutMs) {
        IntEndpointEntity ep = new IntEndpointEntity();
        ep.setProtocol(IntegrationProtocol.REST.name());
        ep.setPath(COMPONENTS_PATH);
        ep.setSuccessRule("{\"path\":\"ok\",\"equals\":true}");
        ep.setTimeoutMs(timeoutMs);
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
        return ep;
    }

    /**
     * 携带离线假凭据执行指定接口定义。
     *
     * @param endpoint 接口实体定义
     * @param params   业务参数
     * @return 协议执行结果
     */
    private ProtocolExecutionResult executeEndpoint(IntEndpointEntity endpoint, Map<String, Object> params) {
        AuthResolver.ResolvedAuth auth = new AuthResolver.ResolvedAuth(Map.of(API_TOKEN_HEADER, FAKE_TOKEN), Map.of());
        return adapter.execute(new ProtocolExecutionContext(system, endpoint, auth, params, Map.of()));
    }

    /**
     * 处理本地模拟请求：完整接收请求并记录快照，按当前故障模式返回预设 JSON、直接断开或阻塞等待释放。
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
        requestCount.incrementAndGet();

        MockFaultMode mode = faultMode.get();
        if (mode == MockFaultMode.DROP_WITHOUT_RESPONSE) {
            // 完整收包后不发送任何状态行与响应体，直接关闭底层连接模拟服务端异常断连
            exchange.close();
            return;
        }
        if (mode == MockFaultMode.HANG_UNTIL_RELEASED) {
            HangControl control = hangControl.get();
            try {
                if (control != null) {
                    boolean released = control.releaseHang().await(LATCH_WAIT_SECONDS, TimeUnit.SECONDS);
                    if (!released) {
                        log.warn("模拟服务端阻塞等待超过保护上限 {} 秒，主动关闭连接", LATCH_WAIT_SECONDS);
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                log.debug("模拟服务端阻塞等待被中断，准备关闭连接: reason={}", ex.getMessage());
            } finally {
                exchange.close();
                if (control != null) {
                    control.handlerFinished().countDown();
                }
            }
            return;
        }

        String reply = nextReply.get();
        byte[] bytes = (reply != null ? reply : "{\"ok\":false}").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(CONTENT_TYPE_HEADER, "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(reply != null ? HTTP_OK : HTTP_INTERNAL_ERROR, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
