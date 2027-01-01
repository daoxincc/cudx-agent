package com.cudx.cloud.auth.security;

import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.auth.service.impl.AuthFacadeServiceImpl;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.OAuth2SessionConstants;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/** 使用独立客户端和本地缓存模拟两个认证实例，仅连接本机专用测试端口。 */
@EnabledIfSystemProperty(named = "cudx.redis.test.port", matches = "[1-9][0-9]{0,4}")
class AuthSharedStorageTest {

    private static LettuceConnectionFactory first;
    private static LettuceConnectionFactory second;

    private final String user = UuidV7Util.nextId().toString();
    private final StringRedisTemplate left = new StringRedisTemplate(first);
    private final StringRedisTemplate right = new StringRedisTemplate(second);
    private final OAuth2SessionService nodeA = new OAuth2SessionService(left);
    private final OAuth2SessionService nodeB = new OAuth2SessionService(right);

    /** 初始化两个独立连接工厂。 */
    @BeforeAll
    static void connect() {
        int port = Integer.parseInt(System.getProperty("cudx.redis.test.port"));
        first = new LettuceConnectionFactory("127.0.0.1", port);
        second = new LettuceConnectionFactory("127.0.0.1", port);
        first.afterPropertiesSet();
        second.afterPropertiesSet();
    }

    /** 释放本次测试的连接资源。 */
    @AfterAll
    static void disconnect() {
        first.destroy();
        second.destroy();
    }

    /** 一个实例写入授权，另一个读取并轮换，原实例只能查到新令牌。 */
    @Test
    void rotationIsVisibleAcrossInstances() {
        var writer = new RedisOAuth2AuthorizationService(left, nodeA, 600L);
        var reader = new RedisOAuth2AuthorizationService(right, nodeB, 600L);
        var original = authorization("old");
        var renewed = authorization("new");
        String index = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + user;
        try {
            writer.save(original);
            var stored = reader.findByToken(user + "-old-refresh", OAuth2TokenType.REFRESH_TOKEN);
            assertEquals(original.getId(), stored.getId());
            assertEquals(user, stored.getPrincipalName());
            assertEquals(original.getId(), reader.findByToken(user + "-old-access", OAuth2TokenType.ACCESS_TOKEN).getId());
            assertEquals(Set.of(user + "-old"), right.opsForSet().members(index));

            reader.save(renewed);
            reader.remove(stored);
            assertNull(writer.findById(original.getId()));
            assertNull(writer.findByToken(user + "-old-access", OAuth2TokenType.ACCESS_TOKEN));
            assertNull(writer.findByToken(user + "-old-refresh", OAuth2TokenType.REFRESH_TOKEN));
            assertNull(left.opsForValue().get(OAuth2SessionConstants.REDIS_SESSION_PREFIX + user + "-old"));
            assertEquals(renewed.getId(), writer.findByToken(user + "-new-refresh", OAuth2TokenType.REFRESH_TOKEN).getId());
            assertEquals(renewed.getId(), writer.findByToken(user + "-new-access", OAuth2TokenType.ACCESS_TOKEN).getId());
            assertEquals(Set.of(user + "-new"), left.opsForSet().members(index));
        } finally {
            writer.remove(original);
            reader.remove(renewed);
        }
    }

    /** 首次登记故障后恢复，跨节点撤销只生效一次。 */
    @Test
    void retryThenRemoteRevocationClearsLocalFallback() {
        var unstable = spy(left);
        doThrow(new IllegalStateException("首次登记失败")).doCallRealMethod().when(unstable).opsForValue();
        var recovering = new OAuth2SessionService(unstable);
        String key = OAuth2SessionConstants.REDIS_SESSION_PREFIX + user;
        Instant deadline = Instant.now().plusSeconds(120);
        try {
            recovering.registerSession(user, user, deadline);
            assertNull(right.opsForValue().get(key));
            recovering.registerSession(user, user, deadline);
            assertEquals(user, right.opsForValue().get(key));
            long ttl = right.getExpire(key, TimeUnit.MILLISECONDS);
            assertTrue(ttl > 0 && ttl <= 120_000);
            assertEquals(1L, nodeB.revokeAllUserSessions(user));
            assertNull(right.opsForValue().get(key));
            assertEquals(0L, recovering.revokeAllUserSessions(user));
        } finally {
            nodeB.revokeSession(user, user);
        }
    }

    /**
     * 两个实例并发下线同一用户，合计精确且不影响其他用户。
     *
     * @throws Exception 并发执行失败或超时
     */
    @Test
    void concurrentRevocationsCountEachSessionOnce() throws Exception {
        String other = user + "-other";
        String prefix = OAuth2SessionConstants.REDIS_SESSION_PREFIX;
        String index = OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + user;
        Set<String> ids = Set.of(user + "-a", user + "-b", user + "-c");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            nodeB.registerSession(other, other, null);
            ids.forEach(id -> nodeA.registerSession(id, user, null));
            assertEquals(ids, right.opsForSet().members(index));
            // 两边都取得真实索引快照后再删除，避免线程调度使测试退化为串行撤销。
            var barrier = new CyclicBarrier(2);
            var revokerA = synchronizedReader(left, index, barrier);
            var revokerB = synchronizedReader(right, index, barrier);
            var a = pool.submit(UserContextHolder.wrapCallable(() -> revokerA.revokeAllUserSessions(user)));
            var b = pool.submit(UserContextHolder.wrapCallable(() -> revokerB.revokeAllUserSessions(user)));
            assertEquals(ids.size(), a.get(20, TimeUnit.SECONDS) + b.get(20, TimeUnit.SECONDS));
            ids.forEach(id -> assertNull(right.opsForValue().get(prefix + id)));
            assertTrue(left.opsForSet().members(index).isEmpty());
            assertEquals(other, left.opsForValue().get(prefix + other));
            assertEquals(1L, nodeA.revokeAllUserSessions(other));
        } finally {
            ids.forEach(id -> nodeA.revokeSession(id, user));
            nodeB.revokeSession(other, other);
        }
    }

    /**
     * 构建带会话声明的独立授权。
     *
     * @param version 令牌版本
     * @return 测试授权
     */
    private OAuth2Authorization authorization(String version) {
        String id = user + "-" + version;
        var client = RegisteredClient.withId(user).clientId("web")
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN).build();
        Instant now = Instant.now();
        var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, id + "-access", now, now.plusSeconds(120));
        return OAuth2Authorization.withRegisteredClient(client).principalName(user)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .token(access, metadata -> metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME,
                        Map.of("jti", id, "sub", user)))
                .refreshToken(new OAuth2RefreshToken(id + "-refresh", now, now.plusSeconds(600))).build();
    }

    /**
     * 只在读完索引后同步两个实例，读写均走真实存储。
     *
     * @param template 实例独立客户端
     * @param index 用户会话索引
     * @param barrier 双方读取完成的同步点
     * @return 带同步点的会话服务
     */
    private OAuth2SessionService synchronizedReader(StringRedisTemplate template, String index, CyclicBarrier barrier) {
        var client = spy(template);
        var sets = spy(template.opsForSet());
        doReturn(sets).when(client).opsForSet();
        doAnswer(invocation -> {
            Object snapshot = invocation.callRealMethod();
            barrier.await(10, TimeUnit.SECONDS);
            return snapshot;
        }).when(sets).members(index);
        return new OAuth2SessionService(client);
    }

    /**
     * 两个 JVM 同时续签同一令牌，只允许一个返回成功并留下可用授权。
     *
     * @param directory 子进程输出目录
     * @throws Exception 进程启动或等待失败
     */
    @Test
    void onlyOneProcessCanRefresh(@TempDir Path directory) throws Exception {
        var store = new RedisOAuth2AuthorizationService(left, nodeA, 600L);
        var old = authorization("old");
        Path output = directory.resolve("worker.log");
        Process child = null;
        try {
            store.save(old);
            child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"), AuthSharedStorageTest.class.getName(),
                    System.getProperty("cudx.redis.test.port"), user)
                    .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            boolean parentWon = attempt(left, user, "parent", () -> awaitPeer(left, user, "parent", "child"));
            assertTrue(child.waitFor(30, TimeUnit.SECONDS));
            String log = Files.readString(output);
            assertEquals(0, child.exitValue(), log);
            assertTrue(log.contains("result=true") || log.contains("result=false"), log);
            assertEquals(!parentWon, log.contains("result=true"), "同一刷新令牌必须恰好成功一次");

            String winner = user + (parentWon ? "-parent" : "-child");
            String loser = user + (parentWon ? "-child" : "-parent");
            assertNull(store.findByToken(user + "-old-refresh", OAuth2TokenType.REFRESH_TOKEN));
            assertNull(store.findByToken(loser + "-refresh", OAuth2TokenType.REFRESH_TOKEN));
            assertNull(store.findByToken(loser + "-access", OAuth2TokenType.ACCESS_TOKEN));
            var current = store.findByToken(winner + "-refresh", OAuth2TokenType.REFRESH_TOKEN);
            assertEquals(winner + "-access", current.getAccessToken().getToken().getTokenValue());
            assertEquals(Set.of(winner), right.opsForSet().members(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + user));
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
            store.remove(old);
            for (String side : List.of("parent", "child")) {
                store.remove(store.findByToken(user + "-" + side + "-refresh", OAuth2TokenType.REFRESH_TOKEN));
                left.delete("cudx:auth:test:" + user + ":" + side);
            }
        }
    }

    /**
     * 独立进程使用自己的连接和授权服务参与续签。
     *
     * @param args 本机测试端口与本次用户编号
     */
    public static void main(String[] args) {
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(args[0]));
        factory.afterPropertiesSet();
        try {
            var template = new StringRedisTemplate(factory);
            System.out.println("result=" + attempt(template, args[1], "child",
                    () -> awaitPeer(template, args[1], "child", "parent")));
        } finally {
            factory.destroy();
        }
    }

    /**
     * 在用户查询时同步两个进程，保证双方都已读取原授权。
     *
     * @param template 当前进程的独立连接
     * @param id 本次用户编号
     * @param side 当前进程名称
     * @param onRead 读到原授权后的同步或故障注入动作
     * @return 是否成功签发新令牌
     */
    private static boolean attempt(StringRedisTemplate template, String id, String side, Runnable onRead) {
        String key = id + "-" + side;
        var facade = createFacade(template, id, side, onRead);
        try {
            var result = facade.refresh(id + "-old-refresh");
            assertEquals(key + "-refresh", result.refreshToken());
            assertEquals(key + "-access", result.accessToken());
            return true;
        } catch (BusinessException ex) {
            if (AuthErrorCode.REFRESH_TOKEN_INVALID.messageCode().equals(ex.getMessageCode())) {
                return false;
            }
            throw ex;
        }
    }

    /**
     * 在两个独立进程都读到旧授权后放行。
     *
     * @param template 当前进程的连接
     * @param id 测试用户编号
     * @param side 当前进程名称
     * @param peer 对端进程名称
     */
    static void awaitPeer(StringRedisTemplate template, String id, String side, String peer) {
        String prefix = "cudx:auth:test:" + id + ":";
        template.opsForList().leftPush(prefix + side, "ready");
        template.expire(prefix + side, Duration.ofMinutes(1));
        assertEquals("ready", template.opsForList().rightPop(prefix + peer, Duration.ofSeconds(30)));
    }

    /** 读到旧授权后断开客户端，恢复后必须仍可使用旧令牌且不遗留失败请求的会话。 */
    @Test
    void disconnectedWriterCannotReplaceSharedAuthorization() {
        var store = new RedisOAuth2AuthorizationService(right, nodeB, 600L);
        var old = authorization("old");
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(System.getProperty("cudx.redis.test.port")));
        factory.afterPropertiesSet();
        var client = new StringRedisTemplate(factory);
        try {
            store.save(old);
            var failure = assertThrows(BusinessException.class, () -> attempt(client, user, "failed", factory::stop));
            assertEquals(AuthErrorCode.REFRESH_TOKEN_ISSUE_FAILED.messageCode(), failure.getMessageCode());
            assertEquals(old.getId(), store.findByToken(user + "-old-refresh", OAuth2TokenType.REFRESH_TOKEN).getId());
            assertNull(store.findByToken(user + "-failed-refresh", OAuth2TokenType.REFRESH_TOKEN));
            assertEquals(Set.of(user + "-old"), right.opsForSet().members(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + user));

            factory.start();
            assertTrue(attempt(client, user, "retry", () -> assertTrue(factory.isRunning())));
            assertNull(store.findByToken(user + "-old-refresh", OAuth2TokenType.REFRESH_TOKEN));
            assertEquals(user + "-retry-access", store.findByToken(user + "-retry-refresh",
                    OAuth2TokenType.REFRESH_TOKEN).getAccessToken().getToken().getTokenValue());
        } finally {
            factory.destroy();
            store.remove(old);
            store.remove(store.findByToken(user + "-retry-refresh", OAuth2TokenType.REFRESH_TOKEN));
            store.remove(store.findByToken(user + "-failed-refresh", OAuth2TokenType.REFRESH_TOKEN));
        }
    }

    /** 刷新索引已指向其他授权时，旧快照不能删除新归属的索引。 */
    @Test
    void staleSnapshotCannotConsumeReassignedToken() {
        var store = new RedisOAuth2AuthorizationService(right, nodeB, 600L);
        var old = authorization("old");
        var current = OAuth2Authorization.from(old).id(UuidV7Util.nextId().toString()).build();
        var renewed = authorization("new");
        try {
            store.save(old);
            store.save(current);
            store.save(renewed);
            assertFalse(store.consumeRefreshToken(old, renewed));
            assertEquals(current.getId(), store.findByToken(user + "-old-refresh", OAuth2TokenType.REFRESH_TOKEN).getId());
        } finally {
            store.remove(current);
            store.remove(old);
            store.remove(renewed);
        }
    }

    /**
     * 为进程内调用与 HTTP 服务共用相同的门面及授权存储配置。
     *
     * @param template 本进程的存储连接
     * @param id 测试用户编号
     * @param side 节点标识
     * @param onRead 读到原授权后的同步动作
     * @return 认证门面
     */
    static AuthFacadeServiceImpl createFacade(StringRedisTemplate template, String id, String side, Runnable onRead) {
        var sessions = new OAuth2SessionService(template);
        var store = new RedisOAuth2AuthorizationService(template, sessions, 600L);
        var client = RegisteredClient.withId(id).clientId("web")
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN).build();
        var users = mock(CudxUserDetailsService.class);
        when(users.loadUserByIdAndOrg(UUID.fromString(id), null, false)).thenAnswer(invocation -> {
            onRead.run();
            return new CudxUserDetails(new CudxUserDetails.InitSpec(id, "default", "alice", "测试用户", "hash",
                    true, true, id, "ORG", "测试组织", "ALL", List.of(id), List.of(), List.of()));
        });
        String key = id + "-" + side;
        OAuth2TokenGenerator<OAuth2Token> tokens = context -> {
            Instant now = Instant.now();
            if (OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) {
                return new OAuth2RefreshToken(key + "-refresh", now, now.plusSeconds(600));
            }
            return new Jwt(key + "-access", now, now.plusSeconds(120), Map.of("alg", "RS256"),
                    Map.of("sub", id, "jti", key));
        };
        return new AuthFacadeServiceImpl(new InMemoryRegisteredClientRepository(client), store, tokens,
                users, mock(PasswordEncoder.class), mock(SystemAuthClient.class), sessions,
                AuthorizationServerSettings.builder().issuer("https://auth.test").build(), mock(AuditReporter.class), "web");
    }

    /**
     * 两个独立的 HTTP 服务同时处理相同刷新令牌，验证响应、重放和存储状态。
     *
     * @param directory 进程日志与端口文件目录
     * @throws Exception 启动服务或请求失败
     */
    @Test
    void onlyOneHttpRefreshSucceeds(@TempDir Path directory) throws Exception {
        var store = new RedisOAuth2AuthorizationService(left, nodeA, 600L);
        var old = authorization("old");
        try (var a = new RefreshHttpNode(directory, user, "a", "b");
             var b = new RefreshHttpNode(directory, user, "b", "a");
             var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var firstRequest = request(a.endpoint());
            var secondRequest = request(b.endpoint());
            store.save(old);
            var firstResponse = http.sendAsync(firstRequest, HttpResponse.BodyHandlers.ofString());
            var secondResponse = http.sendAsync(secondRequest, HttpResponse.BodyHandlers.ofString());
            var one = firstResponse.get(45, TimeUnit.SECONDS);
            var two = secondResponse.get(45, TimeUnit.SECONDS);
            boolean firstWon = one.statusCode() == 200;
            var success = firstWon ? one : two;
            assertEquals(200, success.statusCode(), success.body());
            assertInvalid(firstWon ? two : one);

            String winner = user + (firstWon ? "-a" : "-b");
            String loser = user + (firstWon ? "-b" : "-a");
            var json = JsonMapper.shared().readTree(success.body());
            assertEquals(0, json.required("code").asInt());
            var data = json.required("data");
            assertEquals(winner + "-access", data.required("accessToken").asString());
            assertEquals(winner + "-refresh", data.required("refreshToken").asString());
            assertEquals("Bearer", data.required("tokenType").asString());

            // 向双方重放旧刷新令牌，确认拒绝后也未影响胜方会话。
            assertInvalid(http.send(firstRequest, HttpResponse.BodyHandlers.ofString()));
            assertInvalid(http.send(secondRequest, HttpResponse.BodyHandlers.ofString()));
            assertNull(store.findById(old.getId()));
            assertNull(store.findByToken(user + "-old-refresh", OAuth2TokenType.REFRESH_TOKEN));
            assertNull(store.findByToken(loser + "-refresh", OAuth2TokenType.REFRESH_TOKEN));
            assertNull(store.findByToken(loser + "-access", OAuth2TokenType.ACCESS_TOKEN));
            var current = store.findByToken(winner + "-refresh", OAuth2TokenType.REFRESH_TOKEN);
            assertEquals(current.getId(), store.findByToken(winner + "-access", OAuth2TokenType.ACCESS_TOKEN).getId());
            assertEquals(Set.of(winner), right.opsForSet().members(OAuth2SessionConstants.REDIS_USER_SESSIONS_PREFIX + user));
            assertEquals(user, right.opsForValue().get(OAuth2SessionConstants.REDIS_SESSION_PREFIX + winner));
            assertNull(right.opsForValue().get(OAuth2SessionConstants.REDIS_SESSION_PREFIX + loser));
        } finally {
            store.remove(old);
            for (String side : List.of("a", "b")) {
                store.remove(store.findByToken(user + "-" + side + "-refresh", OAuth2TokenType.REFRESH_TOKEN));
                left.delete("cudx:auth:test:" + user + ":" + side);
            }
        }
    }

    /**
     * 构造携带同一枚原始刷新令牌的请求。
     *
     * @param endpoint 当前节点的续签地址
     * @return 请求对象
     */
    private HttpRequest request(URI endpoint) {
        String body = JsonMapper.shared().writeValueAsString(Map.of("refreshToken", user + "-old-refresh"));
        return HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(40))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    /**
     * 区分业务拒绝与过滤器拒绝，确保失败响应不含令牌。
     *
     * @param response 续签失败响应
     */
    private void assertInvalid(HttpResponse<String> response) {
        assertEquals(401, response.statusCode(), response.body());
        var json = JsonMapper.shared().readTree(response.body());
        assertEquals(AuthErrorCode.REFRESH_TOKEN_INVALID.messageCode(), json.required("messageCode").asString());
        assertTrue(json.path("data").isMissingNode() || json.path("data").isNull());
    }
}
