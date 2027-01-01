package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.security.OAuth2SessionConstants;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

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
}
