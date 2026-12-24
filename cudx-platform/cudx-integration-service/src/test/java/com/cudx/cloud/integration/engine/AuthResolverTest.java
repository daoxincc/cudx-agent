package com.cudx.cloud.integration.engine;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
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
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private IntSystemEntity buildSystem(String authType, Map<String, Object> config) {
        IntSystemEntity entity = new IntSystemEntity();
        entity.setId(UUID.randomUUID());
        entity.setAuthType(authType);
        entity.setAuthConfigEnc(cryptoService.encryptConfig(config));
        return entity;
    }
}
