package com.cudx.cloud.runtime.integration;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.enums.AgentMode;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.support.HttpRequestWrapper;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 跨微服务声明式 {@code @HttpExchange} 契约、身份与审计头透传、HMAC 内部签名验签及并发多租户隔离集成测试。
 * <p>
 * 基于本地真实 HTTP 协议栈（{@link HttpServer} + Spring {@link RestClient} + {@link HttpServiceProxyFactory}），
 * 零外部中间件依赖验证 {@code cudx-agent-runtime} 与 {@code cudx-platform-admin} / {@code cudx-integration-service}
 * 之间的完整跨服务调用链路。
 */
class CrossServiceIntegrationTest {

    private static final String SHARED_SECRET = "cudx-cross-service-test-secret-key";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final InternalAuthSigner signer = new InternalAuthSigner(true, SHARED_SECRET, 300L, Clock.systemUTC());

    private HttpServer mockServer;
    private int serverPort;

    @BeforeEach
    void setUp() throws IOException {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        serverPort = mockServer.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        AuditRequestContextHolder.clear();
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    @Test
    @DisplayName("跨服务调用 AgentAppInternalClient：透传用户/组织/审计头与 HMAC 签名，反序列化 R<AgentAppRuntimeConfig>")
    void agentAppInternalClient_propagatesSignedContextAndDeserializesContract() {
        UUID appId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();

        AtomicReference<String> receivedTenant = new AtomicReference<>();
        AtomicReference<String> receivedTraceId = new AtomicReference<>();
        AtomicReference<Boolean> signatureValid = new AtomicReference<>(false);

        mockServer.createContext("/api/v1/agents/internal/" + appId + "/runtime", exchange -> {
            receivedTenant.set(firstHeader(exchange, AuthHeaderConstants.HEADER_TENANT_ID));
            receivedTraceId.set(firstHeader(exchange, AuthHeaderConstants.HEADER_TRACE_ID));
            signatureValid.set(signer.verify(name -> firstHeader(exchange, name)));

            AgentAppRuntimeConfig cfg = new AgentAppRuntimeConfig(
                    appId, "erp-copilot", "ERP 助手", versionId, 3, AgentMode.REACT,
                    modelId, "erp-prompt", 2, "你是 ERP 助手", "", List.of(), Map.of(),
                    List.of(), List.of("order-skill"), List.of("order_create"), List.of(),
                    true, false, "你好", List.of("查订单")
            );
            writeJson(exchange, 200, R.ok(cfg));
        });
        mockServer.start();

        UserContextHolder.set(new UserContext(
                "u-100", "alice", "tenant-alpha",
                Set.of("ADMIN"), Set.of("ai:chat:use"), false,
                orgId.toString(), "ORG_ALPHA", DataScopeType.ORG_AND_CHILD, Set.of(orgId.toString())
        ));
        AuditRequestContextHolder.set(new AuditRequestContext("trace-cross-001", "10.0.0.8", "/chat", "sess-1"));

        AgentAppInternalClient client = createProxy(AgentAppInternalClient.class, null);
        R<AgentAppRuntimeConfig> response = client.getRuntimeConfig(appId, "tenant-alpha", false);

        assertTrue(signatureValid.get(), "下游微服务 HMAC 内部签名校验必须通过");
        assertEquals("tenant-alpha", receivedTenant.get());
        assertEquals("trace-cross-001", receivedTraceId.get());
        assertNotNull(response);
        assertEquals(0, response.code());
        assertNotNull(response.data());
        assertEquals(appId, response.data().appId());
        assertEquals("erp-copilot", response.data().appCode());
        assertEquals(List.of("order_create"), response.data().toolCodes());
    }

    @Test
    @DisplayName("跨服务调用 IntegrationClient.invoke：POST 契约体与 Idempotency-Key 头完整透传并返回解析数据")
    void integrationClient_invokesDownstreamOverHttpWithIdempotencyHeader() {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        AtomicReference<Boolean> sigOk = new AtomicReference<>(false);

        mockServer.createContext("/api/v1/integration/internal/invoke", exchange -> {
            sigOk.set(signer.verify(name -> firstHeader(exchange, name)));
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedBody.set(body);

            IntegrationInvokeResponse resp = new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 42L,
                    "{\"orderId\":\"ORD-2026\"}", Map.of("orderId", "ORD-2026"), ""
            );
            writeJson(exchange, 200, R.ok(resp));
        });
        mockServer.start();

        UserContextHolder.set(user("u-200", "tenant-erp"));
        IntegrationClient client = createProxy(IntegrationClient.class, null);

        IntegrationInvokeRequest req = new IntegrationInvokeRequest(
                "tenant-erp", "order_create", "AGENT", "run-int-01",
                Map.of("amount", 199), Map.of("Idempotency-Key", "idem_abc123")
        );
        R<IntegrationInvokeResponse> result = client.invoke(req);

        assertTrue(sigOk.get());
        assertNotNull(capturedBody.get());
        assertTrue(capturedBody.get().contains("idem_abc123"));
        assertTrue(capturedBody.get().contains("order_create"));
        assertNotNull(result);
        assertEquals(0, result.code());
        assertTrue(result.data().success());
        assertEquals("ORD-2026", result.data().extractedData().get("orderId"));
    }

    @Test
    @DisplayName("跨服务防篡改集成：签名后若 X-Tenant-Id 被中间篡改，下游服务端验签拒绝并返回 401")
    void crossService_rejectsTamperedTenantHeaderWith401() {
        UUID appId = UUID.randomUUID();
        mockServer.createContext("/api/v1/agents/internal/" + appId + "/runtime", exchange -> {
            if (!signer.verify(name -> firstHeader(exchange, name))) {
                writeJson(exchange, 401, R.fail(401, "内部服务调用签名校验失败"));
                return;
            }
            writeJson(exchange, 200, R.ok(null));
        });
        mockServer.start();

        UserContextHolder.set(user("u-attacker", "tenant-b"));
        // 模拟恶意中间人/越权篡改：签名后将 X-Tenant-Id 改为 tenant-a
        ClientHttpRequestInterceptor tamperInterceptor = (request, body, execution) -> {
            request.getHeaders().set(AuthHeaderConstants.HEADER_TENANT_ID, "tenant-a");
            return execution.execute(request, body);
        };

        AgentAppInternalClient tamperedClient = createProxy(AgentAppInternalClient.class, tamperInterceptor);

        assertThrows(HttpClientErrorException.Unauthorized.class,
                () -> tamperedClient.getRuntimeConfig(appId, "tenant-a", false));
    }

    @Test
    @DisplayName("跨服务多租户并发扇出：10 个虚拟线程并发调用下游服务，各租户上下文与 HMAC 签名严格隔离零串扰")
    void crossService_concurrentMultiTenantFanOutPreservesTenantIsolation() throws Exception {
        mockServer.createContext("/api/v1/agents/internal/grants/TOOL", exchange -> {
            if (!signer.verify(name -> firstHeader(exchange, name))) {
                writeJson(exchange, 401, R.fail(401, "invalid signature"));
                return;
            }
            String headerTenant = firstHeader(exchange, AuthHeaderConstants.HEADER_TENANT_ID);
            String query = exchange.getRequestURI().getQuery();
            String queryTenant = query != null && query.startsWith("tenantId=")
                    ? query.substring("tenantId=".length()) : "";
            if (!headerTenant.equals(queryTenant)) {
                writeJson(exchange, 403, R.fail(403, "cross-tenant mismatch"));
                return;
            }
            writeJson(exchange, 200, R.ok(Map.of("tool-" + headerTenant, List.of("ROLE_" + headerTenant))));
        });
        mockServer.start();

        AgentAppInternalClient client = createProxy(AgentAppInternalClient.class, null);
        List<Future<String>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10; i++) {
                String tenant = (i % 2 == 0) ? "tenant-alpha" : "tenant-beta";
                UserContext ctx = user("u-" + i, tenant);
                futures.add(pool.submit(() -> UserContextHolder.runWith(ctx, () -> {
                    R<Map<String, List<String>>> res = client.listAssetGrantMap("TOOL", tenant);
                    assertEquals(0, res.code());
                    assertTrue(res.data().containsKey("tool-" + tenant));
                    return tenant;
                })));
            }
            for (int i = 0; i < 10; i++) {
                String expected = (i % 2 == 0) ? "tenant-alpha" : "tenant-beta";
                assertEquals(expected, futures.get(i).get(10, TimeUnit.SECONDS));
            }
        }
    }

    private <T> T createProxy(Class<T> clientType, ClientHttpRequestInterceptor postSignInterceptor) {
        ClientHttpRequestInterceptor rewriteHost = (request, body, execution) -> {
            URI origin = request.getURI();
            URI rewritten = URI.create("http://127.0.0.1:" + serverPort + origin.getRawPath()
                    + (origin.getRawQuery() != null ? "?" + origin.getRawQuery() : ""));
            HttpRequest wrapped = new HttpRequestWrapper(request) {
                @Override
                public URI getURI() {
                    return rewritten;
                }
            };
            return execution.execute(wrapped, body);
        };

        ClientHttpRequestInterceptor contextAndSign = (request, body, execution) -> {
            HttpHeaders headers = request.getHeaders();
            UserContext ctx = UserContextHolder.get();
            if (ctx != null && ctx.isAuthenticated()) {
                headers.set(AuthHeaderConstants.HEADER_USER_ID, ctx.userId());
                headers.set(AuthHeaderConstants.HEADER_USER_NAME, ctx.username());
                headers.set(AuthHeaderConstants.HEADER_TENANT_ID, ctx.tenantId());
                headers.set(AuthHeaderConstants.HEADER_USER_ADMIN, String.valueOf(ctx.admin()));
                if (ctx.activeOrgId() != null) {
                    headers.set(AuthHeaderConstants.HEADER_ORG_ID, ctx.activeOrgId());
                }
                if (ctx.dataScope() != null) {
                    headers.set(AuthHeaderConstants.HEADER_DATA_SCOPE, ctx.dataScope().name());
                }
            }
            AuditRequestContext audit = AuditRequestContextHolder.get();
            if (audit != null && audit.traceId() != null) {
                headers.set(AuthHeaderConstants.HEADER_TRACE_ID, audit.traceId());
            }
            signer.signHeaders(headers);
            return execution.execute(request, body);
        };

        RestClient.Builder builder = RestClient.builder()
                .requestInterceptor(rewriteHost)
                .requestInterceptor(contextAndSign);
        if (postSignInterceptor != null) {
            builder.requestInterceptor(postSignInterceptor);
        }
        HttpServiceProxyFactory factory = HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(builder.build()))
                .build();
        return factory.createClient(clientType);
    }

    private void writeJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String firstHeader(HttpExchange exchange, String name) {
        return exchange.getRequestHeaders().getFirst(name);
    }

    private static UserContext user(String userId, String tenantId) {
        return new UserContext(
                userId, userId, tenantId,
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        );
    }
}
