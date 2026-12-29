package com.cudx.cloud.runtime.execution;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.runtime.entity.AgentRunEntity;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.mapper.AgentRunMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AgentRunCoordinator} 并发有序发布、延迟 Redis 缓冲排空与 Redis 写入失败兜底测试（覆盖 RUN-01）。
 */
@ExtendWith(MockitoExtension.class)
class AgentRunCoordinatorOrderedRelayTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ListOperations<String, String> listOps;
    @Mock
    private ValueOperations<String, String> valueOps;
    @Mock
    private AgentRunMapper agentRunMapper;

    @BeforeAll
    static void initMybatisLambdaCache() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), AgentRunEntity.class);
    }

    @Test
    void shouldMaintainStrictSequentialOrderUnderConcurrentPublishAndDrainRedisBeforeDbTerminal() throws Exception {
        List<String> redisList = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean dbUpdated = new AtomicBoolean(false);
        AtomicBoolean redisHadTerminalWhenDbUpdated = new AtomicBoolean(false);

        lenient().when(redisTemplate.opsForList()).thenReturn(listOps);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        lenient().when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(listOps.rightPush(anyString(), anyString())).thenAnswer(inv -> {
            // 人为制造 Redis 写入延迟，验证 completeRun 必须等待尾帧落入 Redis 后才置 DB 终态
            Thread.sleep(25);
            String json = inv.getArgument(1);
            redisList.add(json);
            return (long) redisList.size();
        });
        when(agentRunMapper.update(any())).thenAnswer(inv -> {
            dbUpdated.set(true);
            boolean hasDone = redisList.stream().anyMatch(s -> s.contains("\"event\":\"done\""));
            redisHadTerminalWhenDbUpdated.set(hasDone);
            return 1;
        });

        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                redisTemplate, agentRunMapper, null, new ObjectMapper(), false);
        try {
            String runId = "run-order-1";
            UUID sessionId = UUID.randomUUID();
            coordinator.acquireSessionLock("default", sessionId, runId);
            coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                    runId, "default", "u1", sessionId, UUID.randomUUID(), UUID.randomUUID(), new SseEmitter(5000L)));

            // 多线程并发发布 12 条事件制造乱序竞争
            ExecutorService pool = Executors.newFixedThreadPool(4);
            CountDownLatch startLatch = new CountDownLatch(1);
            CountDownLatch doneLatch = new CountDownLatch(12);
            for (int i = 0; i < 12; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        startLatch.await(2, TimeUnit.SECONDS);
                        coordinator.publishEvent(runId, "token", Map.of("idx", idx));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }
            startLatch.countDown();
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS));
            pool.shutdownNow();

            coordinator.publishEvent(runId, "done", Map.of("ok", true));
            coordinator.completeRun(runId, AgentRunStatus.DONE, null);

            assertTrue(dbUpdated.get(), "应更新数据库终态");
            assertTrue(redisHadTerminalWhenDbUpdated.get(), "更新 DB 终态时终态事件必须已排空写入 Redis");

            // 校验 Redis 缓冲内 seq 严格递增 1..13 无乱序无丢失
            ObjectMapper om = new ObjectMapper();
            assertEquals(13, redisList.size());
            for (int i = 0; i < 13; i++) {
                AgentRunCoordinator.BufferedSseEvent ev = om.readValue(
                        redisList.get(i), AgentRunCoordinator.BufferedSseEvent.class);
                assertEquals(i + 1L, ev.seq(), "Redis 缓冲内序号必须严格连续递增");
            }
            assertDoesNotThrow(() -> coordinator.acquireSessionLock("default", sessionId, "run-next"));
        } finally {
            coordinator.shutdown();
        }
    }

    @Test
    void shouldFinalizeDbAndReleaseSessionLockEvenWhenRedisWriteFails() {
        lenient().when(redisTemplate.opsForList()).thenReturn(listOps);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        lenient().when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(listOps.rightPush(anyString(), anyString())).thenThrow(new RuntimeException("redis unavailable"));

        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                redisTemplate, agentRunMapper, null, new ObjectMapper(), false);
        try {
            String runId = "run-redis-fail-1";
            UUID sessionId = UUID.randomUUID();
            coordinator.acquireSessionLock("default", sessionId, runId);
            coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                    runId, "default", "u1", sessionId, UUID.randomUUID(), UUID.randomUUID(), new SseEmitter(5000L)));

            coordinator.publishEvent(runId, "done", Map.of("ok", true));
            coordinator.completeRun(runId, AgentRunStatus.DONE, null);

            // 即使 Redis 写入失败，仍须更新 DB 终态并释放会话锁
            verify(agentRunMapper).update(any());
            assertDoesNotThrow(() -> coordinator.acquireSessionLock("default", sessionId, "run-after-fail"));
        } finally {
            coordinator.shutdown();
        }
    }
}
