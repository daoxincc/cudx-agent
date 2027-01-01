package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.AuthScopeSnapshot;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.JwtTokenUtil;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.client.loadbalancer.reactive.ReactorLoadBalancerExchangeFilterFunction;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.server.reactive.ReactorHttpHandlerAdapter;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.adapter.WebHttpHandlerBuilder;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link GatewayAuthScopeResolver} 动态权限版本实时刷新、失效阻断与防 431 透传单元测试。
 */
@ExtendWith(MockitoExtension.class)
class GatewayAuthScopeResolverTest {

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    @Mock
    private ReactiveValueOperations<String, String> valueOps;

    @Mock
    private OAuth2JwtVerifier jwtVerifier;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer mockSystemServer;
    private final AtomicReference<AuthScopeSnapshot> serverSnapshot = new AtomicReference<>();
    private final AtomicInteger serverCalls = new AtomicInteger();

    private volatile HttpStatus scopeStatus = HttpStatus.OK;
    private volatile R<AuthScopeSnapshot> scopeResult;
    private volatile Runnable beforeResponse;
    private GatewayAuthScopeResolver resolver;
    private ReactorLoadBalancerExchangeFilterFunction passthroughLb;
    private String scopeUri;

    @BeforeEach
    void setUp() throws Exception {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        lenient().when(valueOps.set(anyString(), anyString(), any(Duration.class))).thenReturn(Mono.just(true));

        mockSystemServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockSystemServer.createContext("/api/v1/system/internal/auth/scope-snapshot", exchange -> {
            serverCalls.incrementAndGet();
            AuthScopeSnapshot snap = serverSnapshot.get();
            if (beforeResponse != null) {
                beforeResponse.run();
            }
            byte[] body = objectMapper.writeValueAsString(scopeResult != null ? scopeResult : R.ok(snap)).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(scopeStatus.value(), body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        mockSystemServer.start();

        passthroughLb = new ReactorLoadBalancerExchangeFilterFunction(null, List.of()) {
            @Override
            public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
                return next.exchange(request);
            }
        };
        scopeUri = "http://127.0.0.1:" + mockSystemServer.getAddress().getPort()
                + "/api/v1/system/internal/auth/scope-snapshot";

        OAuth2JwtProperties props = new OAuth2JwtProperties();
        props.setSystemScopeUri(scopeUri);
        props.setDynamicScopeEnabled(true);
        props.setSessionRedisFailOpen(true);
        resolver = new GatewayAuthScopeResolver(passthroughLb, redisTemplate, props, objectMapper);
    }

    @AfterEach
    void tearDown() {
        if (mockSystemServer != null) {
            mockSystemServer.stop(0);
        }
    }

    @Test
    @DisplayName("Redis 缓存命中且版本号一致时零 RPC 直接返回权威快照权限")
    void resolveLatestClaims_usesCachedSnapshotWhenVersionMatches() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        JwtTokenUtil.JwtClaims oldJwtClaims = buildClaims(userId, orgId, DataScopeType.ALL.name(), List.of());

        AuthScopeSnapshot cached = new AuthScopeSnapshot(
                "2:1", true, false, orgId.toString(), "FIN",
                DataScopeType.ORG.name(), List.of(orgId.toString()), "",
                List.of("AUDITOR"), List.of("audit:read")
        );
        String tenantKey = AuthScopeCacheConstants.tenantVersionKey("tenant-1");
        String userKey = AuthScopeCacheConstants.userVersionKey("tenant-1", userId.toString());
        String snapKey = AuthScopeCacheConstants.snapshotKey("tenant-1", userId.toString(), orgId.toString());
        when(valueOps.multiGet(List.of(tenantKey, userKey, snapKey)))
                .thenReturn(Mono.just(List.of("2", "1", objectMapper.writeValueAsString(cached))));

        JwtTokenUtil.JwtClaims resolved = resolver.resolveLatestClaims(oldJwtClaims).block();
        assertNotNull(resolved);
        assertEquals(DataScopeType.ORG.name(), resolved.dataScope());
        assertEquals(List.of(orgId.toString()), resolved.allowedOrgIds());
        assertEquals(List.of("AUDITOR"), resolved.roles());
        assertEquals(0, serverCalls.get());
    }

    @Test
    @DisplayName("权限版本号变化时立即回源系统服务，旧令牌收缩为最新 SELF 权限")
    void resolveLatestClaims_refreshesFromSystemServiceOnVersionMismatch() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        JwtTokenUtil.JwtClaims staleJwt = buildClaims(userId, orgId, DataScopeType.ALL.name(), List.of());

        AuthScopeSnapshot staleSnapshot = new AuthScopeSnapshot(
                "1:0", true, false, orgId.toString(), "FIN",
                DataScopeType.ALL.name(), List.of(), "",
                List.of("MANAGER"), List.of("sys:user:manage")
        );
        AuthScopeSnapshot latestSnapshot = new AuthScopeSnapshot(
                "2:0", true, false, orgId.toString(), "FIN",
                DataScopeType.SELF.name(), List.of(), "",
                List.of("VIEWER"), List.of("menu:chat")
        );
        serverSnapshot.set(latestSnapshot);

        String tenantKey = AuthScopeCacheConstants.tenantVersionKey("tenant-1");
        String userKey = AuthScopeCacheConstants.userVersionKey("tenant-1", userId.toString());
        String snapKey = AuthScopeCacheConstants.snapshotKey("tenant-1", userId.toString(), orgId.toString());
        when(valueOps.multiGet(List.of(tenantKey, userKey))).thenReturn(Mono.just(List.of("2", "0")));
        when(valueOps.multiGet(List.of(tenantKey, userKey, snapKey)))
                .thenReturn(Mono.just(List.of("2", "0", objectMapper.writeValueAsString(staleSnapshot))));

        JwtTokenUtil.JwtClaims resolved = resolver.resolveLatestClaims(staleJwt).block();
        assertNotNull(resolved);
        assertEquals(DataScopeType.SELF.name(), resolved.dataScope());
        assertEquals(List.of("VIEWER"), resolved.roles());
        assertEquals(List.of("menu:chat"), resolved.permissions());
        assertEquals(1, serverCalls.get());
    }

    @Test
    @DisplayName("账号被禁用或当前激活组织任职被撤除时返回空信号触发网关 401 即时阻断")
    void resolveLatestClaims_blocksImmediatelyWhenSnapshotRevoked() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        JwtTokenUtil.JwtClaims staleJwt = buildClaims(userId, orgId, DataScopeType.ORG.name(), List.of(orgId.toString()));

        serverSnapshot.set(AuthScopeSnapshot.revoked("3:1"));

        String tenantKey = AuthScopeCacheConstants.tenantVersionKey("tenant-1");
        String userKey = AuthScopeCacheConstants.userVersionKey("tenant-1", userId.toString());
        String snapKey = AuthScopeCacheConstants.snapshotKey("tenant-1", userId.toString(), orgId.toString());
        when(valueOps.multiGet(List.of(tenantKey, userKey, snapKey)))
                .thenReturn(Mono.just(Arrays.asList("3", "1", null)));

        assertNull(resolver.resolveLatestClaims(staleJwt).block());
        assertEquals(1, serverCalls.get());
    }

    @Test
    @DisplayName("大组织树（250 个子组织）通过网关透传时切换为 X-Allowed-Org-Ref 杜绝 431 且通过 HMAC 签名")
    void gatewayFilter_usesAllowedOrgRefForLargeOrgTreeAndSignsHeaders() {
        UUID userId = UUID.randomUUID();
        List<String> largeOrgs = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            largeOrgs.add(UUID.randomUUID().toString());
        }
        UUID activeOrgId = UUID.fromString(largeOrgs.get(0));
        String expectedRef = AuthScopeCacheConstants.computeOrgSetRef(largeOrgs);

        JwtTokenUtil.JwtClaims jwtClaims = buildClaims(userId, activeOrgId, DataScopeType.ORG_AND_CHILD.name(), List.of());
        serverSnapshot.set(new AuthScopeSnapshot(
                "1:0", true, false, activeOrgId.toString(), "HQ",
                DataScopeType.ORG_AND_CHILD.name(), largeOrgs, expectedRef,
                List.of("GROUP_LEADER"), List.of("sys:user:list")
        ));

        String tenantKey = AuthScopeCacheConstants.tenantVersionKey("tenant-1");
        String userKey = AuthScopeCacheConstants.userVersionKey("tenant-1", userId.toString());
        String snapKey = AuthScopeCacheConstants.snapshotKey("tenant-1", userId.toString(), activeOrgId.toString());
        when(valueOps.multiGet(List.of(tenantKey, userKey))).thenReturn(Mono.just(List.of("1", "0")));
        when(valueOps.multiGet(List.of(tenantKey, userKey, snapKey)))
                .thenReturn(Mono.just(Arrays.asList("1", "0", null)));
        when(jwtVerifier.verify("big-org-jwt")).thenReturn(Mono.just(jwtClaims));

        GatewayAuthProperties gwProps = new GatewayAuthProperties();
        JwtAuthGlobalFilter filter = new JwtAuthGlobalFilter(jwtVerifier, gwProps);
        filter.setAuthScopeResolver(resolver);

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/system/users")
                        .header(AuthHeaderConstants.AUTHORIZATION, "Bearer big-org-jwt")
                        .header(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF, "spoofed-ref")
                        .build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        filter.filter(exchange, ex -> {
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertNotNull(forwarded.get());
        ServerHttpRequest downstream = forwarded.get().getRequest();
        assertEquals("", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS));
        assertEquals(expectedRef, downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF));
        assertTrue(InternalAuthSigner.defaultEnabled().verify(downstream.getHeaders()::getFirst));
    }

    @Test
    @DisplayName("严格模式（failOpen=false）下 Redis 异常应拒绝令牌，高可用模式回退 JWT 声明")
    void resolveLatestClaims_respectsFailOpenAndFailClosedPolicies() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        JwtTokenUtil.JwtClaims jwtClaims = buildClaims(userId, orgId, DataScopeType.ORG.name(), List.of(orgId.toString()));

        when(valueOps.multiGet(any())).thenReturn(Mono.error(new RuntimeException("redis down")));

        // 默认 failOpen=true 回退 JWT 声明
        JwtTokenUtil.JwtClaims fallback = resolver.resolveLatestClaims(jwtClaims).block();
        assertNotNull(fallback);
        assertEquals(DataScopeType.ORG.name(), fallback.dataScope());

        // 严格模式 scopeRefreshFailOpen=false 独立生效（即使 sessionRedisFailOpen=true 也拒绝访问）
        OAuth2JwtProperties strictProps = new OAuth2JwtProperties();
        strictProps.setSystemScopeUri(scopeUri);
        strictProps.setDynamicScopeEnabled(true);
        strictProps.setSessionRedisFailOpen(true);
        strictProps.setScopeRefreshFailOpen(false);
        GatewayAuthScopeResolver strictResolver = new GatewayAuthScopeResolver(
                passthroughLb, redisTemplate, strictProps, objectMapper);
        assertNull(strictResolver.resolveLatestClaims(jwtClaims).block());
        assertFalse(strictProps.resolveScopeRefreshFailOpen());
    }

    private static JwtTokenUtil.JwtClaims buildClaims(
            UUID userId,
            UUID activeOrgId,
            String dataScope,
            List<String> allowedOrgIds
    ) {
        long now = Instant.now().getEpochSecond();
        return new JwtTokenUtil.JwtClaims(
                userId.toString(),
                "alice",
                "爱丽丝",
                "tenant-1",
                List.of("MANAGER"),
                List.of("sys:user:list"),
                false,
                now,
                now + 3600,
                activeOrgId.toString(),
                "FIN",
                dataScope,
                allowedOrgIds,
                ""
        );
    }

    /** 系统服务生成响应后用户版本发生变化，两个节点都应拒绝旧权限。 */
    @Test
    @EnabledIfSystemProperty(named = "cudx.redis.test.port", matches = "[1-9][0-9]{0,4}")
    void bothGatewaysRejectSnapshotRevokedDuringRefresh() {
        int port = Integer.parseInt(System.getProperty("cudx.redis.test.port"));
        var first = new LettuceConnectionFactory("127.0.0.1", port);
        var second = new LettuceConnectionFactory("127.0.0.1", port);
        UUID user = UUID.randomUUID();
        UUID org = UUID.randomUUID();
        var claims = buildClaims(user, org, DataScopeType.ALL.name(), List.of());
        String version = AuthScopeCacheConstants.userVersionKey(claims.tenantId(), user.toString());
        String snapshot = AuthScopeCacheConstants.snapshotKey(claims.tenantId(), user.toString(), org.toString());
        first.afterPropertiesSet();
        second.afterPropertiesSet();
        var writer = new StringRedisTemplate(second);
        try {
            var a = createNode(first, scopeUri);
            var b = createNode(second, scopeUri);
            when(jwtVerifier.verify("test-session")).thenReturn(Mono.just(claims));
            writer.opsForValue().set(version, "1", Duration.ofMinutes(1));
            serverSnapshot.set(new AuthScopeSnapshot("0:1", true, false, org.toString(), "FIN",
                    DataScopeType.ALL.name(), List.of(), "", List.of("MANAGER"), List.of("sys:user:list")));
            // 在 HTTP 响应返回前发布撤销快照，确保第一个节点已经开始回源。
            beforeResponse = () -> {
                writer.opsForValue().set(version, "2", Duration.ofMinutes(1));
                writer.opsForValue().set(snapshot, objectMapper.writeValueAsString(AuthScopeSnapshot.revoked("0:2")),
                        Duration.ofMinutes(1));
            };
            assertRejected(a);
            assertEquals("2", writer.opsForValue().get(version));
            assertRejected(b);
            assertEquals(1, serverCalls.get());
        } finally {
            writer.delete(List.of(version, snapshot));
            first.destroy();
            second.destroy();
        }
    }

    /**
     * 经网关过滤器验证拒绝响应且未转发到下游。
     *
     * @param scopes 节点权限解析器
     */
    private void assertRejected(GatewayAuthScopeResolver scopes) {
        var filter = new JwtAuthGlobalFilter(jwtVerifier, new GatewayAuthProperties());
        filter.setAuthScopeResolver(scopes);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/system/users")
                .header(AuthHeaderConstants.AUTHORIZATION, "Bearer test-session").build());
        var forwarded = new AtomicInteger();
        filter.filter(exchange, request -> {
            forwarded.incrementAndGet();
            return Mono.empty();
        }).block(Duration.ofSeconds(10));
        assertEquals(0, forwarded.get());
        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        var body = objectMapper.readTree(exchange.getResponse().getBodyAsString().block());
        assertEquals(CommonErrorCode.UNAUTHORIZED.messageCode(), body.required("messageCode").asString());
    }

    /** 回源时租户版本已推进，响应版本与最新版本一致时应采用新权限。 */
    @Test
    void acceptsNewerSnapshotConfirmedByVersionRead() {
        UUID user = UUID.randomUUID();
        UUID org = UUID.randomUUID();
        var claims = buildClaims(user, org, DataScopeType.ALL.name(), List.of());
        String tenantKey = AuthScopeCacheConstants.tenantVersionKey(claims.tenantId());
        String userKey = AuthScopeCacheConstants.userVersionKey(claims.tenantId(), user.toString());
        String snapshotKey = AuthScopeCacheConstants.snapshotKey(claims.tenantId(), user.toString(), org.toString());
        when(valueOps.multiGet(List.of(tenantKey, userKey, snapshotKey)))
                .thenReturn(Mono.just(Arrays.asList("2", "1", null)));
        when(valueOps.multiGet(List.of(tenantKey, userKey))).thenReturn(Mono.just(List.of("3", "1")));
        serverSnapshot.set(new AuthScopeSnapshot("3:1", true, false, org.toString(), "FIN",
                DataScopeType.SELF.name(), List.of(), "", List.of("VIEWER"), List.of("menu:chat")));

        var latest = resolver.resolveLatestClaims(claims).block(Duration.ofSeconds(5));
        assertNotNull(latest);
        assertEquals(List.of("menu:chat"), latest.permissions());
        assertEquals(DataScopeType.SELF.name(), latest.dataScope());
        assertEquals(1, serverCalls.get());
    }

    /** 同一版本的请求共用在途查询，但复核失败后立即重试必须重新读取系统服务。 */
    @Test
    void sharesPendingRefreshAndReleasesItBeforeRetry() {
        UUID user = UUID.randomUUID();
        UUID org = UUID.randomUUID();
        var claims = buildClaims(user, org, DataScopeType.ALL.name(), List.of());
        String tenantKey = AuthScopeCacheConstants.tenantVersionKey(claims.tenantId());
        String userKey = AuthScopeCacheConstants.userVersionKey(claims.tenantId(), user.toString());
        String snapshotKey = AuthScopeCacheConstants.snapshotKey(claims.tenantId(), user.toString(), org.toString());
        when(valueOps.multiGet(List.of(tenantKey, userKey, snapshotKey)))
                .thenReturn(Mono.just(Arrays.asList("3", "1", null)));
        var versions = new AtomicReference<Mono<List<String>>>(Mono.error(new IllegalStateException("复核失败")));
        when(valueOps.multiGet(List.of(tenantKey, userKey))).thenAnswer(call -> versions.get());
        serverSnapshot.set(new AuthScopeSnapshot("3:1", true, false, org.toString(), "FIN",
                DataScopeType.SELF.name(), List.of(), "", List.of("VIEWER"), List.of("menu:chat")));

        // 用同步信号阻塞第一次 HTTP 响应，保证两次订阅都发生在响应返回之前。
        Sinks.One<Boolean> release = Sinks.one();
        beforeResponse = () -> release.asMono().block(Duration.ofSeconds(5));
        var first = resolver.resolveLatestClaims(claims).toFuture();
        var second = resolver.resolveLatestClaims(claims)
                .switchIfEmpty(Mono.defer(() -> {
                    assertEquals(1, serverCalls.get());
                    verify(valueOps).multiGet(List.of(tenantKey, userKey));
                    versions.set(Mono.just(List.of("3", "1")));
                    return resolver.resolveLatestClaims(claims);
                })).toFuture();
        assertEquals(Sinks.EmitResult.OK, release.tryEmitValue(true));
        assertNull(Mono.fromFuture(first).block(Duration.ofSeconds(8)));
        var recovered = Mono.fromFuture(second).block(Duration.ofSeconds(8));
        assertNotNull(recovered);
        assertEquals(List.of("menu:chat"), recovered.permissions());
        assertEquals(2, serverCalls.get());
    }

    /**
     * 真实 HTTP 入口验证显式拒绝与依赖不可用分开处理，不能拿旧声明覆盖拒绝结果。
     *
     * @throws Exception 本机 HTTP 请求失败
     */
    @Test
    void httpScopeDenialNeverForwardsEvenWithFallbackEnabled() throws Exception {
        UUID user = UUID.randomUUID();
        UUID org = UUID.randomUUID();
        var claims = buildClaims(user, org, DataScopeType.ALL.name(), List.of());
        String tenantKey = AuthScopeCacheConstants.tenantVersionKey(claims.tenantId());
        String userKey = AuthScopeCacheConstants.userVersionKey(claims.tenantId(), user.toString());
        String snapshotKey = AuthScopeCacheConstants.snapshotKey(claims.tenantId(), user.toString(), org.toString());
        when(valueOps.multiGet(List.of(tenantKey, userKey, snapshotKey)))
                .thenReturn(Mono.just(Arrays.asList("1", "2", null)));
        when(valueOps.multiGet(List.of(tenantKey, userKey))).thenReturn(Mono.just(List.of("1", "2")));
        when(jwtVerifier.verify("test-session")).thenReturn(Mono.just(claims));
        var active = new AuthScopeSnapshot("1:2", true, false, org.toString(), "FIN",
                DataScopeType.SELF.name(), List.of(), "", List.of("VIEWER"), List.of("menu:chat"));
        serverSnapshot.set(active);

        var filter = new JwtAuthGlobalFilter(jwtVerifier, new GatewayAuthProperties());
        filter.setAuthScopeResolver(resolver);
        var forwarded = new AtomicInteger();
        var handler = WebHttpHandlerBuilder.webHandler(exchange -> filter.filter(exchange, downstream -> {
            forwarded.incrementAndGet();
            downstream.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
            return downstream.getResponse().setComplete();
        })).build();
        var server = reactor.netty.http.server.HttpServer.create().host("127.0.0.1").port(0)
                .handle(new ReactorHttpHandlerAdapter(handler)).bindNow(Duration.ofSeconds(10));
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/v1/system/users"))
                    .header(AuthHeaderConstants.AUTHORIZATION, "Bearer test-session")
                    .timeout(Duration.ofSeconds(10)).GET().build();
            assertEquals(204, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(1, forwarded.get());
            // 业务失败即使携带旧快照也不可应用。
            scopeResult = new R<>(HttpStatus.FORBIDDEN.value(), "denied", active);
            for (var status : List.of(HttpStatus.OK, HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)) {
                scopeStatus = status;
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(401, response.statusCode(), status.toString());
                assertEquals(CommonErrorCode.UNAUTHORIZED.messageCode(),
                        objectMapper.readTree(response.body()).required("messageCode").asString());
                assertEquals(1, forwarded.get());
            }
            // 服务暂不可用时仍遵守当前测试显式启用的降级策略。
            scopeStatus = HttpStatus.SERVICE_UNAVAILABLE;
            assertEquals(204, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(2, forwarded.get());
            // 回源期间租户版本改变或复核不可用时，即使允许降级也不能转发旧声明。
            when(valueOps.multiGet(List.of(tenantKey, userKey))).thenReturn(Mono.just(List.of("2", "2")));
            assertEquals(401, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            when(valueOps.multiGet(List.of(tenantKey, userKey))).thenReturn(Mono.error(new IllegalStateException("复核失败")));
            assertEquals(401, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(2, forwarded.get());
            assertEquals(7, serverCalls.get());
        } finally {
            server.disposeNow(Duration.ofSeconds(5));
        }
    }

    /**
     * 子进程回源期间父进程发布撤销并返回服务不可用，两个进程都必须拒绝旧声明。
     *
     * @param directory 子进程日志目录
     * @throws Exception 子进程启动、等待或读取日志失败
     */
    @Test
    @EnabledIfSystemProperty(named = "cudx.redis.test.port", matches = "[1-9][0-9]{0,4}")
    void bothProcessesRejectRevocationDuringOutage(@TempDir Path directory) throws Exception {
        String port = System.getProperty("cudx.redis.test.port");
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(port));
        UUID user = UUID.randomUUID();
        UUID org = UUID.randomUUID();
        var claims = buildClaims(user, org, DataScopeType.ALL.name(), List.of());
        String version = AuthScopeCacheConstants.userVersionKey(claims.tenantId(), user.toString());
        String snapshot = AuthScopeCacheConstants.snapshotKey(claims.tenantId(), user.toString(), org.toString());
        factory.afterPropertiesSet();
        var writer = new StringRedisTemplate(factory);
        Process child = null;
        try {
            writer.opsForValue().set(version, "1", Duration.ofMinutes(1));
            scopeStatus = HttpStatus.SERVICE_UNAVAILABLE;
            beforeResponse = () -> {
                writer.opsForValue().set(version, "2", Duration.ofMinutes(1));
                writer.opsForValue().set(snapshot, objectMapper.writeValueAsString(AuthScopeSnapshot.revoked("0:2")),
                        Duration.ofMinutes(1));
            };
            Path output = directory.resolve("gateway.log");
            child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "-cp", System.getProperty("java.class.path"), GatewayAuthScopeResolverTest.class.getName(),
                    port, scopeUri, user.toString(), org.toString())
                    .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            assertTrue(child.waitFor(40, TimeUnit.SECONDS));
            String log = Files.readString(output);
            assertEquals("2", writer.opsForValue().get(version), log);
            when(jwtVerifier.verify("test-session")).thenReturn(Mono.just(claims));
            assertRejected(createNode(factory, scopeUri));
            assertEquals(1, serverCalls.get());
            assertEquals(0, child.exitValue(), log);
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
            writer.delete(List.of(version, snapshot));
            factory.destroy();
        }
    }

    /**
     * 子进程从独立连接读取权限，回源失败后不得采用已撤销的声明。
     *
     * @param args 存储端口、回源地址、用户编号及组织编号
     */
    public static void main(String[] args) {
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(args[0]));
        factory.afterPropertiesSet();
        try {
            var claims = buildClaims(UUID.fromString(args[2]), UUID.fromString(args[3]), DataScopeType.ALL.name(), List.of());
            var node = createNode(factory, args[1]);
            assertNull(node.resolveLatestClaims(claims).block(Duration.ofSeconds(20)), "回源失败后仍返回了已撤销的声明");
        } finally {
            factory.destroy();
        }
    }

    /**
     * 创建启用降级的独立解析节点。
     *
     * @param factory 本机共享存储连接工厂
     * @param uri 模拟系统服务地址
     * @return 权限解析器
     */
    private static GatewayAuthScopeResolver createNode(LettuceConnectionFactory factory, String uri) {
        var props = new OAuth2JwtProperties();
        props.setSystemScopeUri(uri);
        props.setDynamicScopeEnabled(true);
        props.setScopeRefreshFailOpen(true);
        props.setSessionRedisTimeoutMs(5000);
        props.setScopeRefreshTimeoutMs(5000);
        return new GatewayAuthScopeResolver(null, new ReactiveStringRedisTemplate(factory), props, new ObjectMapper());
    }
}
