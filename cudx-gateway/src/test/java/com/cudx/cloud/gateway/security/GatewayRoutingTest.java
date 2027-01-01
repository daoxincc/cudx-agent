package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.AuthScopeSnapshot;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.OAuth2SessionConstants;
import com.cudx.cloud.gateway.CudxGatewayApplication;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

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
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 双进程加载生产网关配置，使用本地服务发现与隔离存储验证真实路由。 */
@EnabledIfSystemProperty(named = "cudx.redis.test.port", matches = "[1-9][0-9]{0,4}")
class GatewayRoutingTest {
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final String USERS = "/api/v1/system/users";
    private final ObjectMapper mapper = new ObjectMapper();
    private final String tenant = UUID.randomUUID().toString();
    private final String user = UUID.randomUUID().toString();
    private final String org = UUID.randomUUID().toString();
    private final String session = UUID.randomUUID().toString();
    private final AtomicInteger refreshes = new AtomicInteger();
    private final ConcurrentLinkedQueue<String> received = new ConcurrentLinkedQueue<>();

    /**
     * 同一令牌经两个网关转发时必须使用当前快照，撤销后不得到达下游。
     *
     * @param directory 隔离的节点日志与端口目录
     * @throws Exception 启动或请求失败
     */
    @Test
    void routesOnlyCurrentPermissions(@TempDir Path directory) throws Exception {
        String port = System.getProperty("cudx.redis.test.port");
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(port));
        var key = new RSAKeyGenerator(2048).keyID(session).generate();
        String token = issueToken(key);
        String sessionKey = OAuth2SessionConstants.REDIS_SESSION_PREFIX + session;
        String version = AuthScopeCacheConstants.userVersionKey(tenant, user);
        String snapshot = AuthScopeCacheConstants.snapshotKey(tenant, user, org);
        var server = downstream(key);
        factory.afterPropertiesSet();
        var store = new StringRedisTemplate(factory);
        try (var client = HttpClient.newHttpClient();
             var first = launch(directory.resolve("a"), server, port);
             var second = launch(directory.resolve("b"), server, port)) {
            var nodes = List.of(first.address(), second.address());
            store.opsForValue().set(sessionKey, session, TTL);
            store.opsForValue().set(version, "1", TTL);
            var active = new AuthScopeSnapshot("0:1", true, false, org, "FIN", DataScopeType.SELF.name(),
                    List.of(), "", List.of("VIEWER"), List.of("sys:user:list"));
            store.opsForValue().set(snapshot, mapper.writeValueAsString(active), TTL);
            for (String node : nodes) {
                check(client, node + USERS, token, 200);
                check(client, node + "/api/v1/system/internal/status", token, 403);
            }
            assertEquals(List.of(user + ":sys:user:list", user + ":sys:user:list"), List.copyOf(received));
            assertEquals(0, refreshes.get());

            // 仅推进版本，两个节点必须分别通过服务发现回源，不能沿用旧快照。
            store.opsForValue().set(version, "2", TTL);
            var pending = nodes.stream().map(node -> client.sendAsync(request(node + USERS, token),
                    HttpResponse.BodyHandlers.ofString())).toList();
            for (var response : pending) {
                assertEquals(200, response.get(20, TimeUnit.SECONDS).statusCode());
            }
            assertEquals(2, refreshes.get());
            assertEquals(List.of(user + ":sys:user:list", user + ":sys:user:list",
                    user + ":sys:user:read", user + ":sys:user:read"), List.copyOf(received));

            // 单独删除会话，确认未到期的令牌也立即失效。
            assertTrue(store.delete(sessionKey));
            for (String node : nodes) {
                check(client, node + USERS, token, 401);
            }
            assertEquals(4, received.size());
            assertEquals(2, refreshes.get());

            // 先确认会话恢复后能正常转发，再单独验证权限撤销。
            store.opsForValue().set(sessionKey, session, TTL);
            for (String node : nodes) {
                check(client, node + USERS, token, 200);
            }
            assertEquals(6, received.size());
            assertEquals(4, refreshes.get());
            store.opsForValue().set(version, "3", TTL);
            store.opsForValue().set(snapshot, mapper.writeValueAsString(AuthScopeSnapshot.revoked("0:3")), TTL);
            for (String node : nodes) {
                check(client, node + USERS, token, 401);
            }
            assertEquals(6, received.size());
            assertEquals(4, refreshes.get());
        } finally {
            server.stop(0);
            store.delete(List.of(sessionKey, version, snapshot));
            factory.destroy();
        }
    }

    /**
     * 签发携带旧权限的测试令牌。
     *
     * @param key 本轮临时签名密钥
     * @return 已签名令牌
     * @throws Exception 签名失败
     */
    private String issueToken(RSAKey key) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject(user).jwtID(session).claim("username", "alice")
                .claim("tenantId", tenant).claim("orgId", org).claim("perms", "old")
                .issueTime(new Date()).expirationTime(Date.from(Instant.now().plus(TTL))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    /**
     * 提供验签公钥并记录路由实际转发的用户及权限。
     *
     * @param key 本轮密钥
     * @return 本机监听服务
     * @throws Exception 启动失败
     */
    private HttpServer downstream(RSAKey key) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] keys = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        server.createContext("/oauth2/jwks", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, keys.length);
                exchange.getResponseBody().write(keys);
            }
        });
        var updated = new AuthScopeSnapshot("0:2", true, false, org, "FIN", DataScopeType.SELF.name(),
                List.of(), "", List.of("VIEWER"), List.of("sys:user:read"));
        byte[] result = mapper.writeValueAsBytes(R.ok(updated));
        server.createContext("/api/v1/system/internal/auth/scope-snapshot", exchange -> {
            try (exchange) {
                refreshes.incrementAndGet();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, result.length);
                exchange.getResponseBody().write(result);
            }
        });
        server.createContext("/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                received.add(headers.getFirst(AuthHeaderConstants.HEADER_USER_ID) + ":"
                        + headers.getFirst(AuthHeaderConstants.HEADER_USER_PERMISSIONS));
                exchange.sendResponseHeaders(USERS.equals(exchange.getRequestURI().getPath()) ? 200 : 404, -1);
            }
        });
        server.start();
        return server;
    }

    /**
     * 发起真实 HTTP 请求并核对响应。
     *
     * @param client 测试客户端
     * @param uri 请求地址
     * @param token 测试令牌
     * @param status 预期状态码
     * @throws Exception 请求失败
     */
    private void check(HttpClient client, String uri, String token, int status) throws Exception {
        var response = client.send(request(uri, token), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        if (status == 401 || status == 403) {
            var expected = status == 401 ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.GATEWAY_INTERNAL_FORBIDDEN;
            assertEquals(expected.messageCode(), mapper.readTree(response.body()).required("messageCode").asString());
        }
    }

    /**
     * 构造带令牌的网关请求。
     *
     * @param uri 网关地址
     * @param token 已签名令牌
     * @return 限时请求
     */
    private HttpRequest request(String uri, String token) {
        return HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(15))
                .header(AuthHeaderConstants.AUTHORIZATION, "Bearer " + token).GET().build();
    }

    /**
     * 启动独立网关进程。
     *
     * @param dir 节点目录
     * @param server 本机下游
     * @param port 共享存储端口
     * @return 可关闭节点
     * @throws Exception 无法启动
     */
    private Node launch(Path dir, HttpServer server, String port) throws Exception {
        Files.createDirectories(dir);
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-XX:ActiveProcessorCount=2",
                "-cp", System.getProperty("java.class.path"), GatewayRoutingTest.class.getName(),
                dir.toString(), port, "http://127.0.0.1:" + server.getAddress().getPort())
                .redirectErrorStream(true).redirectOutput(dir.resolve("console.log").toFile()).start();
        return new Node(process, dir);
    }

    /**
     * 管理子进程生命周期。
     *
     * @param process 网关进程
     * @param dir 节点目录
     */
    private record Node(Process process, Path dir) implements AutoCloseable {
        /**
         * 等待随机监听端口发布。
         *
         * @return 节点地址
         * @throws Exception 进程退出或读取失败
         */
        String address() throws Exception {
            Path port = dir.resolve("port");
            long deadline = System.nanoTime() + Duration.ofSeconds(75).toNanos();
            while (process.isAlive() && System.nanoTime() < deadline) {
                if (Files.exists(port) && Files.size(port) > 0) {
                    return "http://127.0.0.1:" + Files.readString(port);
                }
                process.waitFor(100, TimeUnit.MILLISECONDS);
            }
            throw new AssertionError(Files.readString(dir.resolve("console.log")));
        }

        /** 关闭输入流通知子进程释放资源，超时则终止进程。 */
        @Override
        public void close() throws Exception {
            process.getOutputStream().close();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                assertTrue(process.destroyForcibly().waitFor(10, TimeUnit.SECONDS));
            }
        }
    }

    /**
     * 以本地发现地址加载生产路由和过滤器，父进程退出后自动关闭。
     *
     * @param args 节点目录、存储端口及模拟下游地址
     * @throws Exception 节点启动或通信失败
     */
    public static void main(String[] args) throws Exception {
        try (var context = SpringApplication.run(CudxGatewayApplication.class,
                "--server.address=127.0.0.1", "--server.port=0", "--cudx.logging.dir=" + args[0],
                "--spring.cloud.nacos.config.enabled=false", "--spring.cloud.nacos.discovery.enabled=false",
                "--spring.cloud.nacos.config.import-check.enabled=false",
                "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.password=",
                "--spring.data.redis.database=0", "--spring.data.redis.port=" + args[1],
                "--spring.cloud.discovery.client.simple.instances.cudx-auth-service[0].uri=" + args[2],
                "--spring.cloud.discovery.client.simple.instances.cudx-system-service[0].uri=" + args[2])) {
            Files.writeString(Path.of(args[0], "port"), context.getEnvironment().getRequiredProperty("local.server.port"));
            System.in.read();
        }
    }
}
