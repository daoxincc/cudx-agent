package com.cudx.cloud.runtime.execution;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.runtime.entity.AgentRunEntity;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.mapper.AgentRunMapper;
import com.cudx.cloud.runtime.mapper.ChatMessageMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Agent 执行恢复与僵尸任务巡检扫尾单元测试（覆盖 {@link AgentRunCoordinator} 与 {@link AgentRunRecoveryScheduler}）。
 */
@ExtendWith(MockitoExtension.class)
class AgentRunRecoveryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initMybatisMeta() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, AgentRunEntity.class);
        TableInfoHelper.initTableInfo(assistant, ChatMessageEntity.class);
    }

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @Mock
    private AgentRunMapper agentRunMapper;

    @Mock
    private ChatMessageMapper chatMessageMapper;

    @Test
    @DisplayName("僵尸任务恢复：超时 RUNNING 任务收敛为 ERROR、消息收敛为 ERROR 并释放会话互斥锁")
    void recoverStaleRuns_recoversStaleRunsUpdatesMessageAndReleasesLock() {
        UUID sessionId = UUID.randomUUID();
        UUID assistantMsgId = UUID.randomUUID();
        AgentRunEntity staleRun = buildRun("run-stale-1", "tenant-a", "u-1", sessionId, assistantMsgId, AgentRunStatus.RUNNING);

        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(eq("cudx:runtime:session-lock:tenant-a:" + sessionId), eq("run-stale-1"), any(Duration.class)))
                .thenReturn(true);
        when(agentRunMapper.selectList(any())).thenReturn(List.of(staleRun));
        when(agentRunMapper.update(any())).thenReturn(1);

        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                redisTemplate, agentRunMapper, chatMessageMapper, objectMapper, false);

        // 先模拟旧任务占用锁
        coordinator.acquireSessionLock("tenant-a", sessionId, "run-stale-1");

        int recovered = coordinator.recoverStaleRuns(Duration.ofSeconds(90));

        assertEquals(1, recovered);
        verify(agentRunMapper, times(1)).update(any());
        verify(chatMessageMapper, times(1)).update(any());
        String key = "cudx:runtime:session-lock:tenant-a:" + sessionId;
        verify(redisTemplate).execute(any(RedisScript.class), eq(List.of(key)), eq("run-stale-1"));
        verify(redisTemplate, never()).delete(key);
    }

    @Test
    @DisplayName("CAS 防覆盖：巡检期间已被正常收敛的任务 update 返回 0 时，不误改消息且不误释放锁")
    void recoverStaleRuns_skipsAlreadyFinalizedRunsWhenCasMisses() {
        UUID sessionId = UUID.randomUUID();
        UUID assistantMsgId = UUID.randomUUID();
        AgentRunEntity racedRun = buildRun("run-raced", "tenant-a", "u-1", sessionId, assistantMsgId, AgentRunStatus.RUNNING);

        when(agentRunMapper.selectList(any())).thenReturn(List.of(racedRun));
        when(agentRunMapper.update(any())).thenReturn(0);

        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                null, agentRunMapper, chatMessageMapper, objectMapper, false);
        coordinator.acquireSessionLock("tenant-a", sessionId, "run-raced");

        int recovered = coordinator.recoverStaleRuns(Duration.ofSeconds(90));

        assertEquals(0, recovered);
        verify(chatMessageMapper, never()).update(any());
        // 锁未被误释放，新任务仍无法抢占
        assertThrows(BusinessException.class,
                () -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-new"));
    }

    @Test
    @DisplayName("僵尸任务无 assistantMsgId 时仍安全收敛运行记录并释放本地降级锁")
    void recoverStaleRuns_handlesNullAssistantMessageIdGracefully() {
        UUID sessionId = UUID.randomUUID();
        AgentRunEntity staleRun = buildRun("run-no-msg", "tenant-a", "u-1", sessionId, null, AgentRunStatus.RUNNING);

        when(agentRunMapper.selectList(any())).thenReturn(List.of(staleRun));
        when(agentRunMapper.update(any())).thenReturn(1);

        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                null, agentRunMapper, chatMessageMapper, objectMapper, false);
        coordinator.acquireSessionLock("tenant-a", sessionId, "run-no-msg");

        int recovered = coordinator.recoverStaleRuns(Duration.ofSeconds(90));

        assertEquals(1, recovered);
        verify(chatMessageMapper, never()).update(any());
        // 锁已释放，新任务可正常获取会话锁
        assertDoesNotThrow(() -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-after-recovery"));
    }

    @Test
    @DisplayName("Redis 故障时会话互斥锁自动降级本地锁，恢复后仍可安全解锁并重新执行")
    void sessionLock_fallsBackToLocalWhenRedisUnavailable() {
        UUID sessionId = UUID.randomUUID();
        when(redisTemplate.opsForValue()).thenThrow(new RuntimeException("Redis connection refused"));

        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                redisTemplate, null, null, objectMapper, false);

        assertDoesNotThrow(() -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-1"));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-2")).getCode());

        coordinator.releaseSessionLock("tenant-a", sessionId, "run-1");
        assertDoesNotThrow(() -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-2"));
    }

    @Test
    @DisplayName("先取消后绑定 Disposable 时立即自动释放底层流订阅，避免异步竞态泄漏")
    void bindDisposable_disposesImmediatelyWhenRunAlreadyCancelled() {
        AgentRunCoordinator coordinator = AgentRunCoordinator.localOnly(objectMapper);
        coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                "run-race", "tenant-a", "u-1", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new SseEmitter(0L)));

        // 在流式订阅绑定前先收到远程取消信号
        coordinator.handleRemoteCancelSignal("run-race");
        assertTrue(coordinator.isCancelled("run-race"));

        AtomicBoolean disposed = new AtomicBoolean(false);
        Disposable disposable = new Disposable() {
            @Override
            public void dispose() {
                disposed.set(true);
            }

            @Override
            public boolean isDisposed() {
                return disposed.get();
            }
        };

        coordinator.bindDisposable("run-race", disposable);
        assertTrue(disposed.get(), "已取消任务后续绑定的 Disposable 应立即被释放");
    }

    @Test
    @DisplayName("跨节点取消：校验 DB 归属权、忽略已终态任务、仅对运行中任务写入取消标记并广播")
    void requestCancel_enforcesOwnershipAndBroadcastsOnlyForRunningRemoteRun() {
        AgentRunEntity remoteRunning = buildRun("run-remote", "tenant-a", "u-owner",
                UUID.randomUUID(), UUID.randomUUID(), AgentRunStatus.RUNNING);
        AgentRunEntity remoteDone = buildRun("run-done", "tenant-a", "u-owner",
                UUID.randomUUID(), UUID.randomUUID(), AgentRunStatus.DONE);

        when(agentRunMapper.selectById("run-remote")).thenReturn(remoteRunning);
        when(agentRunMapper.selectById("run-done")).thenReturn(remoteDone);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                redisTemplate, agentRunMapper, chatMessageMapper, objectMapper, false);

        // 1. 跨租户或非本人越权取消 -> 403 且不广播
        UserContext attacker = user("u-other", "tenant-a", false);
        assertEquals(403, assertThrows(BusinessException.class,
                () -> coordinator.requestCancel("run-remote", attacker)).getCode());
        verify(redisTemplate, never()).convertAndSend(any(), any());

        // 2. 已终态任务 -> 幂等跳过不广播
        UserContext owner = user("u-owner", "tenant-a", false);
        assertDoesNotThrow(() -> coordinator.requestCancel("run-done", owner));
        verify(redisTemplate, never()).convertAndSend(any(), any());

        // 3. 本人取消远端运行中任务 -> 写 Redis 取消标记并向集群通道广播
        assertDoesNotThrow(() -> coordinator.requestCancel("run-remote", owner));
        verify(valueOps, times(1)).set(eq("cudx:runtime:run-cancelled:run-remote"), eq("1"), any(Duration.class));
        verify(redisTemplate, times(1)).convertAndSend(AgentRunCoordinator.REDIS_CANCEL_CHANNEL, "run-remote");
    }

    @Test
    @DisplayName("AgentRunRecoveryScheduler 启动扫尾与周期巡检使用 90s 阈值，且异常不中断调度")
    void recoveryScheduler_invokesCoordinatorAndSwallowsUnexpectedErrors() {
        AgentRunCoordinator mockCoordinator = mock(AgentRunCoordinator.class);
        AgentRunRecoveryScheduler scheduler = new AgentRunRecoveryScheduler(mockCoordinator);

        scheduler.recoverOnStartup();
        scheduler.recoverPeriodically();
        verify(mockCoordinator, times(2)).recoverStaleRuns(Duration.ofSeconds(90));

        // 模拟底层异常不应向上抛崩调度器
        when(mockCoordinator.recoverStaleRuns(any())).thenThrow(new RuntimeException("DB temporarily unavailable"));
        assertDoesNotThrow(scheduler::recoverOnStartup);
        assertDoesNotThrow(scheduler::recoverPeriodically);
    }

    private static AgentRunEntity buildRun(String runId, String tenantId, String userId,
                                           UUID sessionId, UUID assistantMsgId, AgentRunStatus status) {
        AgentRunEntity entity = new AgentRunEntity();
        entity.setRunId(runId);
        entity.setTenantId(tenantId);
        entity.setUserId(userId);
        entity.setSessionId(sessionId);
        entity.setAssistantMsgId(assistantMsgId);
        entity.setStatus(status.name());
        return entity;
    }

    private static UserContext user(String userId, String tenantId, boolean admin) {
        return new UserContext(userId, userId, tenantId, Set.of("USER"), Set.of(), admin,
                null, null, DataScopeType.SELF, Set.of());
    }

    /**
     * 连接状态变化不能让本机的第二个运行任务进入同一会话。
     * @param initiallyOnline 首次占锁时共享存储是否可用
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void localExclusionSurvivesConnectivityChanges(boolean initiallyOnline) {
        UUID session = UuidV7Util.nextId();
        String key = AgentRunEventBufferSupport.sessionLockKey("tenant-a", session);
        var online = new AtomicBoolean(initiallyOnline);
        when(redisTemplate.opsForValue()).thenAnswer(invocation -> {
            if (!online.get()) {
                throw new IllegalStateException("连接中断");
            }
            return valueOps;
        });
        when(valueOps.setIfAbsent(eq(key), any(String.class), any(Duration.class)))
                .thenReturn(true);
        var coordinator = new AgentRunCoordinator(redisTemplate, null, null, objectMapper, false);
        try {
            coordinator.acquireSessionLock("tenant-a", session, "first");
            online.set(!initiallyOnline);
            var error = assertThrows(BusinessException.class,
                    () -> coordinator.acquireSessionLock("tenant-a", session, "second"));
            assertEquals(RuntimeErrorCode.SESSION_GENERATING_CONFLICT.messageCode(), error.getMessageCode());
            verify(valueOps, never()).setIfAbsent(eq(key), eq("second"), any(Duration.class));
            coordinator.releaseSessionLock("tenant-a", session, "first");
            assertDoesNotThrow(() -> coordinator.acquireSessionLock("tenant-a", session, "next"));
            coordinator.releaseSessionLock("tenant-a", session, "next");
        } finally {
            coordinator.shutdown();
        }
    }
}
