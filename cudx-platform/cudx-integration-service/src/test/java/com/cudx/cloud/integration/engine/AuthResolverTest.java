package com.cudx.cloud.integration.engine;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部系统鉴权解析器单元测试（NONE / API_KEY / BEARER / BASIC / OAUTH2_CLIENT）。
 */
class AuthResolverTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SecretCryptoService cryptoService;
    private AuthResolver authResolver;
    private HttpServer mockTokenServer;

    @BeforeEach
    void setUp() {
        cryptoService = new SecretCryptoService("auth-resolver-test-key", objectMapper);
        IntegrationSecurityProperties props = new IntegrationSecurityProperties();
        props.setStrictExternalOnly(false);
        authResolver = new AuthResolver(cryptoService, objectMapper, props);
    }

    @AfterEach
    void tearDown() {
        if (mockTokenServer != null) {
            mockTokenServer.stop(0);
            mockTokenServer = null;
        }
    }

    @Test
    @DisplayName("NONE / API_KEY / BEARER / BASIC 鉴权方式应正确生成请求头与查询参数")
    void resolve_staticAuthTypes() {
        IntSystemEntity noneSys = buildSystem("NONE", Map.of());
        AuthResolver.ResolvedAuth noneAuth = authResolver.resolve(noneSys);
        assertTrue(noneAuth.headers().isEmpty());
        assertTrue(noneAuth.queryParams().isEmpty());

        IntSystemEntity headerKeySys = buildSystem("API_KEY", Map.of(
                "keyName", "X-Custom-Key", "apiKey", "k-123", "location", "HEADER"));
        AuthResolver.ResolvedAuth headerKeyAuth = authResolver.resolve(headerKeySys);
        assertEquals("k-123", headerKeyAuth.headers().get("X-Custom-Key"));
        assertTrue(headerKeyAuth.queryParams().isEmpty());

        IntSystemEntity queryKeySys = buildSystem("API_KEY", Map.of(
                "keyName", "api_key", "apiKey", "q-456", "location", "QUERY"));
        AuthResolver.ResolvedAuth queryKeyAuth = authResolver.resolve(queryKeySys);
        assertEquals("q-456", queryKeyAuth.queryParams().get("api_key"));
        assertTrue(queryKeyAuth.headers().isEmpty());

        IntSystemEntity bearerSys = buildSystem("BEARER", Map.of(
                "token", "jwt-token", "prefix", "Token"));
        assertEquals("Token jwt-token", authResolver.resolve(bearerSys).headers().get("Authorization"));

        IntSystemEntity basicSys = buildSystem("BASIC", Map.of(
                "username", "alice", "password", "s3cr3t"));
        String expectedBasic = "Basic " + Base64.getEncoder()
                .encodeToString("alice:s3cr3t".getBytes(StandardCharsets.UTF_8));
        assertEquals(expectedBasic, authResolver.resolve(basicSys).headers().get("Authorization"));
    }

    @Test
    @DisplayName("OAUTH2_CLIENT 应拉取 Token、命中本地缓存并在驱逐后重新刷新")
    void resolve_oauth2Client_cachesAndEvictsToken() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        mockTokenServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockTokenServer.createContext("/oauth/token", exchange -> {
            int seq = callCount.incrementAndGet();
            String body = "{\"access_token\":\"tok-" + seq + "\",\"expires_in\":\"3600\"}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        mockTokenServer.start();

        String tokenUrl = "http://127.0.0.1:" + mockTokenServer.getAddress().getPort() + "/oauth/token";
        IntSystemEntity sys = buildSystem("OAUTH2_CLIENT", Map.of(
                "tokenUrl", tokenUrl,
                "clientId", "cid-1",
                "clientSecret", "csec-1",
                "scope", "read write"
        ));

        AuthResolver.ResolvedAuth first = authResolver.resolve(sys);
        AuthResolver.ResolvedAuth second = authResolver.resolve(sys);
        assertEquals("Bearer tok-1", first.headers().get("Authorization"));
        assertEquals("Bearer tok-1", second.headers().get("Authorization"));
        assertEquals(1, callCount.get(), "有效期内应直接命中缓存");

        authResolver.evictToken(sys.getId());
        authResolver.evictToken(null);
        AuthResolver.ResolvedAuth third = authResolver.resolve(sys);
        assertEquals("Bearer tok-2", third.headers().get("Authorization"));
        assertEquals(2, callCount.get(), "驱逐缓存后应重新向认证端点拉取 Token");
    }

    @Test
    @DisplayName("OAUTH2_CLIENT 缺少必填配置、上游 500 或响应缺少 access_token 时应抛出业务异常")
    void resolve_oauth2Client_errorCases() throws Exception {
        IntSystemEntity incomplete = buildSystem("OAUTH2_CLIENT", Map.of("tokenUrl", "http://127.0.0.1:8080/token"));
        BusinessException badCfg = assertThrows(BusinessException.class, () -> authResolver.resolve(incomplete));
        assertEquals(400, badCfg.getCode());

        mockTokenServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockTokenServer.createContext("/err500", exchange -> {
            byte[] bytes = "server error".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        mockTokenServer.createContext("/empty-token", exchange -> {
            byte[] bytes = "{\"expires_in\":\"bad\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        mockTokenServer.start();
        int port = mockTokenServer.getAddress().getPort();

        IntSystemEntity err500Sys = buildSystem("OAUTH2_CLIENT", Map.of(
                "tokenUrl", "http://127.0.0.1:" + port + "/err500",
                "clientId", "cid", "clientSecret", "sec"));
        err500Sys.setId(null);
        BusinessException ex502 = assertThrows(BusinessException.class, () -> authResolver.resolve(err500Sys));
        assertEquals(502, ex502.getCode());

        IntSystemEntity emptyTokenSys = buildSystem("OAUTH2_CLIENT", Map.of(
                "tokenUrl", "http://127.0.0.1:" + port + "/empty-token",
                "clientId", "cid", "clientSecret", "sec"));
        BusinessException exNoToken = assertThrows(BusinessException.class, () -> authResolver.resolve(emptyTokenSys));
        assertEquals(502, exNoToken.getCode());
    }

    @Test
    @DisplayName("双节点场景下未收到 evict 的节点在同配置时命中缓存、凭据变更后必须重新获取令牌且不缓存明文配置")
    void resolve_oauth2Client_twoNodes_unnotifiedNodeRefetchesAfterConfigChange() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        mockTokenServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockTokenServer.createContext("/oauth/token", exchange -> {
            String rawBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> form = parseFormBody(rawBody);
            int seq = callCount.incrementAndGet();
            String secretTag = "fake-secret-v2".equals(form.get("client_secret")) ? "v2" : "v1";
            String token = "tok-" + secretTag + "-" + seq;
            writeJsonResponse(exchange, 200, "{\"access_token\":\"" + token + "\",\"expires_in\":3600}");
        });
        mockTokenServer.start();

        int port = mockTokenServer.getAddress().getPort();
        String tokenUrl = "http://127.0.0.1:" + port + "/oauth/token";
        String baseUrl = "http://127.0.0.1:" + port + "/erp-v1";
        UUID sharedSystemId = UUID.randomUUID();

        IntegrationSecurityProperties props = new IntegrationSecurityProperties();
        props.setStrictExternalOnly(false);
        AuthResolver nodeA = new AuthResolver(cryptoService, objectMapper, props);
        AuthResolver nodeB = new AuthResolver(cryptoService, objectMapper, props);

        String fakeSecretV1 = "fake-secret-v1";
        String encV1 = cryptoService.encryptConfig(Map.of(
                "tokenUrl", tokenUrl,
                "clientId", "fake-client-v1",
                "clientSecret", fakeSecretV1,
                "scope", "orders.read"
        ));
        IntSystemEntity sysV1 = buildOAuth2System(sharedSystemId, "tenant-alpha", baseUrl, encV1);

        // 两节点首次读取相同配置后各自拉取令牌，再次请求同配置均命中各自本地缓存
        String nodeATokenV1 = nodeA.resolve(copySystem(sysV1)).headers().get("Authorization");
        String nodeBTokenV1 = nodeB.resolve(copySystem(sysV1)).headers().get("Authorization");
        assertEquals(2, callCount.get());
        assertEquals(nodeATokenV1, nodeA.resolve(copySystem(sysV1)).headers().get("Authorization"));
        assertEquals(nodeBTokenV1, nodeB.resolve(copySystem(sysV1)).headers().get("Authorization"));
        assertEquals(2, callCount.get(), "两节点同配置二次解析均应命中本地缓存");

        // 模拟节点 A 更新同一 systemId 的加密凭据并仅在节点 A 执行 evictToken，节点 B 未收到任何驱逐通知
        String fakeSecretV2 = "fake-secret-v2";
        String encV2 = cryptoService.encryptConfig(Map.of(
                "tokenUrl", tokenUrl,
                "clientId", "fake-client-v1",
                "clientSecret", fakeSecretV2,
                "scope", "orders.read"
        ));
        IntSystemEntity sysV2 = buildOAuth2System(sharedSystemId, "tenant-alpha", baseUrl, encV2);
        nodeA.evictToken(sharedSystemId);

        String nodeATokenV2 = nodeA.resolve(copySystem(sysV2)).headers().get("Authorization");
        assertNotEquals(nodeATokenV1, nodeATokenV2);
        assertTrue(nodeATokenV2.startsWith("Bearer tok-v2-"));
        assertEquals(3, callCount.get());

        // 节点 B 未收到 evictToken，但因不可逆配置指纹已变化，严禁复用旧 v1 令牌，必须重新拉取 v2 令牌
        String nodeBTokenV2 = nodeB.resolve(copySystem(sysV2)).headers().get("Authorization");
        assertNotEquals(nodeBTokenV1, nodeBTokenV2, "未收到驱逐通知的节点在配置变更后不得继续使用旧令牌");
        assertTrue(nodeBTokenV2.startsWith("Bearer tok-v2-"));
        assertEquals(4, callCount.get());

        // 节点 B 使用新配置再次调用时应命中新缓存
        assertEquals(nodeBTokenV2, nodeB.resolve(copySystem(sysV2)).headers().get("Authorization"));
        assertEquals(4, callCount.get(), "节点 B 刷新新配置令牌后同配置再次调用应命中本地缓存");

    }

    @Test
    @DisplayName("同一 systemId 在租户、baseUrl 或 authConfigEnc 任一变化时即使未驱逐也不得复用旧令牌")
    void resolve_oauth2Client_sameSystemId_invalidatesCacheOnTenantBaseUrlOrCipherChange() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        mockTokenServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockTokenServer.createContext("/oauth/token", exchange -> {
            int seq = callCount.incrementAndGet();
            writeJsonResponse(exchange, 200, "{\"access_token\":\"tok-" + seq + "\",\"expires_in\":3600}");
        });
        mockTokenServer.createContext("/oauth/fail", exchange -> writeJsonResponse(exchange, 500, "fail"));
        mockTokenServer.start();

        int port = mockTokenServer.getAddress().getPort();
        String tokenUrl = "http://127.0.0.1:" + port + "/oauth/token";
        UUID sharedSystemId = UUID.randomUUID();

        String encV1 = cryptoService.encryptConfig(Map.of(
                "tokenUrl", tokenUrl,
                "clientId", "fake-client",
                "clientSecret", "fake-secret",
                "scope", "scope-a"
        ));
        IntSystemEntity baseSys = buildOAuth2System(
                sharedSystemId, "tenant-a", "http://127.0.0.1:" + port + "/sys-a", encV1);

        assertEquals("Bearer tok-1", authResolver.resolve(copySystem(baseSys)).headers().get("Authorization"));
        assertEquals("Bearer tok-1", authResolver.resolve(copySystem(baseSys)).headers().get("Authorization"));
        assertEquals(1, callCount.get(), "相同 systemId 且同配置应命中缓存");

        // 1. 仅租户变化（不调用 evictToken）
        IntSystemEntity tenantChanged = buildOAuth2System(
                sharedSystemId, "tenant-b", "http://127.0.0.1:" + port + "/sys-a", encV1);
        assertEquals("Bearer tok-2", authResolver.resolve(copySystem(tenantChanged)).headers().get("Authorization"));
        assertEquals("Bearer tok-2", authResolver.resolve(copySystem(tenantChanged)).headers().get("Authorization"));
        assertEquals(2, callCount.get(), "租户变更后应重新拉取令牌并命中新缓存");

        // 2. 仅 baseUrl 变化（不调用 evictToken）
        IntSystemEntity baseUrlChanged = buildOAuth2System(
                sharedSystemId, "tenant-b", "http://127.0.0.1:" + port + "/sys-b", encV1);
        assertEquals("Bearer tok-3", authResolver.resolve(copySystem(baseUrlChanged)).headers().get("Authorization"));
        assertEquals("Bearer tok-3", authResolver.resolve(copySystem(baseUrlChanged)).headers().get("Authorization"));
        assertEquals(3, callCount.get(), "baseUrl 变更后应重新拉取令牌并命中新缓存");

        // 3. 仅 authConfigEnc 变化（即使明文重新加密生成新 IV 或 scope 变化，不调用 evictToken）
        String encV2 = cryptoService.encryptConfig(Map.of(
                "tokenUrl", tokenUrl,
                "clientId", "fake-client",
                "clientSecret", "fake-secret",
                "scope", "scope-b"
        ));
        IntSystemEntity encChanged = buildOAuth2System(
                sharedSystemId, "tenant-b", "http://127.0.0.1:" + port + "/sys-b", encV2);
        assertEquals("Bearer tok-4", authResolver.resolve(copySystem(encChanged)).headers().get("Authorization"));
        assertEquals("Bearer tok-4", authResolver.resolve(copySystem(encChanged)).headers().get("Authorization"));
        assertEquals(4, callCount.get(), "authConfigEnc 变更后应重新拉取令牌并命中新缓存");

        // 4. 新配置拉取失败时必须 Fail-Closed 抛异常，严禁降级复用旧令牌
        String brokenEnc = cryptoService.encryptConfig(Map.of(
                "tokenUrl", "http://127.0.0.1:" + port + "/oauth/fail",
                "clientId", "fake-client",
                "clientSecret", "fake-secret-broken"
        ));
        IntSystemEntity brokenSys = buildOAuth2System(
                sharedSystemId, "tenant-b", "http://127.0.0.1:" + port + "/sys-b", brokenEnc);
        BusinessException ex = assertThrows(BusinessException.class, () -> authResolver.resolve(brokenSys));
        assertEquals(502, ex.getCode());
    }

    @Test
    @DisplayName("OAUTH2_CLIENT 并发刷新应合并为单次请求，且在途刷新期间收到驱逐不得污染后续缓存")
    void resolve_oauth2Client_concurrentRefreshCoalescesAndEvictBlocksStaleWriteback() throws Exception {
        AtomicInteger fastCalls = new AtomicInteger(0);
        AtomicInteger slowCalls = new AtomicInteger(0);
        CountDownLatch slowInFlightEntered = new CountDownLatch(1);
        CountDownLatch allowSlowResponse = new CountDownLatch(1);

        try (ExecutorService serverExecutor = UserContextHolder.wrapExecutor(Executors.newVirtualThreadPerTaskExecutor());
             ExecutorService clientExecutor = UserContextHolder.wrapExecutor(Executors.newVirtualThreadPerTaskExecutor())) {
            mockTokenServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            mockTokenServer.setExecutor(serverExecutor);
            try {
                mockTokenServer.createContext("/oauth/concurrent", exchange -> {
                    int seq = fastCalls.incrementAndGet();
                    writeJsonResponse(exchange, 200, "{\"access_token\":\"tok-concurrent-" + seq + "\",\"expires_in\":3600}");
                });
                mockTokenServer.createContext("/oauth/slow", exchange -> {
                    int seq = slowCalls.incrementAndGet();
                    if (seq == 1) {
                        slowInFlightEntered.countDown();
                        try {
                            if (!allowSlowResponse.await(10, TimeUnit.SECONDS)) {
                                throw new IOException("等待放行旧令牌响应超时");
                            }
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new IOException("等待旧令牌响应时被中断", ex);
                        }
                    }
                    writeJsonResponse(exchange, 200, "{\"access_token\":\"tok-slow-" + seq + "\",\"expires_in\":3600}");
                });
                mockTokenServer.start();

                int port = mockTokenServer.getAddress().getPort();
                String encConcurrent = cryptoService.encryptConfig(Map.of(
                        "tokenUrl", "http://127.0.0.1:" + port + "/oauth/concurrent",
                        "clientId", "fake-concurrent-client",
                        "clientSecret", "fake-concurrent-secret"
                ));
                IntSystemEntity concurrentSys = buildOAuth2System(
                        UUID.randomUUID(), "tenant-c", "http://127.0.0.1:" + port + "/c", encConcurrent);

                int concurrency = 6;
                CountDownLatch startGate = new CountDownLatch(1);
                List<Future<String>> futures = new ArrayList<>(concurrency);
                for (int i = 0; i < concurrency; i++) {
                    futures.add(clientExecutor.submit(() -> {
                        startGate.await(5, TimeUnit.SECONDS);
                        return authResolver.resolve(copySystem(concurrentSys)).headers().get("Authorization");
                    }));
                }
                startGate.countDown();
                for (Future<String> future : futures) {
                    assertEquals("Bearer tok-concurrent-1", future.get(5, TimeUnit.SECONDS));
                }
                assertEquals(1, fastCalls.get(), "同配置并发刷新应合并为单次令牌端点请求");

                // 验证在途刷新尚未返回时调用 evictToken，在途旧令牌返回后不得写回污染缓存
                String encSlow = cryptoService.encryptConfig(Map.of(
                        "tokenUrl", "http://127.0.0.1:" + port + "/oauth/slow",
                        "clientId", "fake-slow-client",
                        "clientSecret", "fake-slow-secret"
                ));
                IntSystemEntity slowSys = buildOAuth2System(
                        UUID.randomUUID(), "tenant-s", "http://127.0.0.1:" + port + "/s", encSlow);

                Future<String> inFlight = clientExecutor.submit(
                        () -> authResolver.resolve(copySystem(slowSys)).headers().get("Authorization"));
                assertTrue(slowInFlightEntered.await(5, TimeUnit.SECONDS), "首个令牌刷新请求应进入令牌端点");
                authResolver.evictToken(slowSys.getId());
                // 新刷新必须能在旧响应仍被阻塞时独立完成。
                assertEquals("Bearer tok-slow-2", authResolver.resolve(copySystem(slowSys)).headers().get("Authorization"));
                allowSlowResponse.countDown();

                assertEquals("Bearer tok-slow-1", inFlight.get(5, TimeUnit.SECONDS));
                assertEquals("Bearer tok-slow-2", authResolver.resolve(copySystem(slowSys)).headers().get("Authorization"));
                assertEquals(2, slowCalls.get(), "驱逐发生后的下一次调用必须重新获取令牌，不得复用在途旧刷新结果");
            } finally {
                allowSlowResponse.countDown();
                if (mockTokenServer != null) {
                    mockTokenServer.stop(0);
                    mockTokenServer = null;
                }
            }
        }
    }

    /**
     * 构造带随机主键的外部系统测试实体。
     *
     * @param authType 鉴权方式
     * @param config   明文鉴权配置
     * @return 外部系统实体
     */
    private IntSystemEntity buildSystem(String authType, Map<String, Object> config) {
        IntSystemEntity entity = new IntSystemEntity();
        entity.setId(UUID.randomUUID());
        entity.setAuthType(authType);
        entity.setAuthConfigEnc(cryptoService.encryptConfig(config));
        return entity;
    }

    /**
     * 构造指定系统 ID、租户、基址与密文配置的 OAuth2 外部系统实体。
     *
     * @param id            外部系统 ID
     * @param tenantId      租户 ID
     * @param baseUrl       外部系统基址
     * @param authConfigEnc 加密后的鉴权配置密文
     * @return OAuth2 外部系统实体
     */
    private IntSystemEntity buildOAuth2System(UUID id, String tenantId, String baseUrl, String authConfigEnc) {
        IntSystemEntity entity = new IntSystemEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setBaseUrl(baseUrl);
        entity.setAuthType("OAUTH2_CLIENT");
        entity.setAuthConfigEnc(authConfigEnc);
        return entity;
    }

    /**
     * 复制外部系统实体关键字段，模拟跨节点各自从持久层读取独立实体实例。
     *
     * @param source 源外部系统实体
     * @return 字段一致的独立实体副本
     */
    private IntSystemEntity copySystem(IntSystemEntity source) {
        return buildOAuth2System(
                source.getId(),
                source.getTenantId(),
                source.getBaseUrl(),
                source.getAuthConfigEnc()
        );
    }

    /**
     * 解析 {@code application/x-www-form-urlencoded} 表单请求体。
     *
     * @param rawBody 原始表单字符串
     * @return 解码后的键值对映射
     */
    private Map<String, String> parseFormBody(String rawBody) {
        Map<String, String> result = new LinkedHashMap<>();
        if (rawBody == null || rawBody.isBlank()) {
            return result;
        }
        for (String pair : rawBody.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                result.put(key, value);
            }
        }
        return result;
    }

    /**
     * 向本地回环测试 HTTP 交换写入 JSON 响应。
     *
     * @param exchange   HTTP 交换对象
     * @param statusCode HTTP 状态码
     * @param body       响应体字符串
     * @throws IOException 写入响应流失败时抛出
     */
    private void writeJsonResponse(HttpExchange exchange, int statusCode, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** 短于刷新缓冲时间的令牌不能被强制缓存三十秒。 */
    @Test
    void shortLivedTokensAreNotExtended() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        mockTokenServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockTokenServer.createContext("/short", exchange -> writeJsonResponse(exchange, 200,
                "{\"access_token\":\"short-" + calls.incrementAndGet() + "\",\"expires_in\":1}"));
        mockTokenServer.start();
        IntSystemEntity system = buildSystem("OAUTH2_CLIENT", Map.of(
                "tokenUrl", "http://127.0.0.1:" + mockTokenServer.getAddress().getPort() + "/short",
                "clientId", "fake-id", "clientSecret", "fake-secret"));
        assertEquals("Bearer short-1", authResolver.resolve(system).headers().get("Authorization"));
        assertEquals("Bearer short-2", authResolver.resolve(system).headers().get("Authorization"));
    }
}
