package com.cudx.cloud.runtime.execution;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 两个独立运行协调器共享真实会话锁，验证租约移交后的迟到操作。 */
@EnabledIf("dockerAvailable")
class AgentSessionLeaseIntegrationTest {
    private static final int PORT = 6379;
    private static final String TENANT = "lease-test";
    private static final GenericContainer<?> SERVER = new GenericContainer<>("redis:7-alpine").withExposedPorts(PORT);
    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;

    /**
     * 检测容器运行环境。
     * @return 是否可启动独立实例
     */
    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    /** 仅连接本次测试独立启动的容器。 */
    @BeforeAll
    static void start() {
        SERVER.start();
        connections = new LettuceConnectionFactory(SERVER.getHost(), SERVER.getMappedPort(PORT));
        connections.afterPropertiesSet();
        redis = new StringRedisTemplate(connections);
    }

    /** 释放连接并停止容器。 */
    @AfterAll
    static void stop() {
        if (connections != null) {
            connections.destroy();
        }
        SERVER.stop();
    }

    /** 旧节点迟到的心跳和结束通知不得影响新节点的锁。 */
    @Test
    void staleHeartbeatAndCompletionRespectNewOwner() {
        var session = UuidV7Util.nextId();
        String key = AgentRunEventBufferSupport.sessionLockKey(TENANT, session);
        var first = new AgentRunCoordinator(redis, null, null, new ObjectMapper(), false);
        var second = new AgentRunCoordinator(redis, null, null, new ObjectMapper(), false);
        try {
            first.acquireSessionLock(TENANT, session, "first");
            first.startRun(new AgentRunCoordinator.StartRunCommand("first", TENANT, "user", session, null, null, null));
            var conflict = assertThrows(BusinessException.class,
                    () -> second.acquireSessionLock(TENANT, session, "second"));
            assertEquals(RuntimeErrorCode.SESSION_GENERATING_CONFLICT.messageCode(), conflict.getMessageCode());

            // 缩短租约，验证当前持有者确实可续期。
            assertTrue(redis.expire(key, Duration.ofSeconds(60)));
            ReflectionTestUtils.invokeMethod(first, "tickHeartbeats");
            assertTrue(redis.getExpire(key, TimeUnit.SECONDS) > 60);

            // 立即过期，避免通过休眠猜测两个节点的执行时序。
            assertTrue(redis.expire(key, Duration.ZERO));
            second.acquireSessionLock(TENANT, session, "second");
            assertEquals("second", redis.opsForValue().get(key));
            assertTrue(redis.expire(key, Duration.ofSeconds(60)));
            ReflectionTestUtils.invokeMethod(first, "tickHeartbeats");
            long remaining = redis.getExpire(key, TimeUnit.SECONDS);
            assertTrue(remaining > 0 && remaining <= 60, "旧任务不得续期新租约，实际剩余秒数 " + remaining);
            first.completeRun("first", AgentRunStatus.DONE, null);
            assertEquals("second", redis.opsForValue().get(key));
            second.releaseSessionLock(TENANT, session, "second");
            assertFalse(redis.hasKey(key));
        } finally {
            first.shutdown();
            second.shutdown();
        }
    }
}
