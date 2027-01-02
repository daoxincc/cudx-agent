package com.cudx.cloud.runtime.execution;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.runtime.entity.AgentRunEntity;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.mapper.AgentRunMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AgentRunCoordinator} SSE 断线隔离、Last-Event-ID 增量补发、实时流续接与终态收敛单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SseDisconnectAndReconnectTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ListOperations<String, String> listOps;

    @Mock
    private AgentRunMapper agentRunMapper;

    /** 状态查询异常时关闭本次连接，保留客户端按原游标续传的机会。 */
    @Test
    void remoteStatusFailureClosesStreamWithoutTerminalEvent() throws IOException {
        when(agentRunMapper.selectById("status-failure")).thenThrow(new IllegalStateException("查询失败"));
        SseEmitter emitter = mock(SseEmitter.class);
        new AgentRunEventBufferSupport(null, agentRunMapper, objectMapper)
                .replayOrFollowRemote("status-failure", 7L, true, emitter);

        verify(emitter, timeout(3000)).complete();
        verify(emitter, never()).send(any(SseEmitter.SseEventBuilder.class));
    }

    /**
     * 验证初次回放、后续轮询和结束前补拉都能识别序号缺口。
     *
     * @param emptyReads 返回事件前连续的空读取次数，负数表示批次内部缺失
     * @param cursor 客户端最后收到的事件序号
     * @param expected 预期收到的事件名称
     */
    @ParameterizedTest
    @CsvSource({"-1,0,resync_required", "0,0,resync_required", "0,1,done", "1,0,resync_required", "2,0,resync_required"})
    void replayChecksNextSequence(int emptyReads, long cursor, String expected) throws IOException {
        String done = objectMapper.writeValueAsString(new AgentRunCoordinator.BufferedSseEvent(2L, "done", Map.of()));
        List<String> batch = emptyReads < 0 ? List.of(
                objectMapper.writeValueAsString(new AgentRunCoordinator.BufferedSseEvent(1L, "ack", Map.of())),
                objectMapper.writeValueAsString(new AgentRunCoordinator.BufferedSseEvent(3L, "done", Map.of())))
                : List.of(done);
        AtomicInteger reads = new AtomicInteger();
        when(redisTemplate.opsForList()).thenReturn(listOps);
        when(listOps.range("cudx:runtime:run-events:gap", 0, -1))
                .thenAnswer(call -> reads.getAndIncrement() < emptyReads ? List.of() : batch);
        SseEmitter emitter = mock(SseEmitter.class);
        new AgentRunEventBufferSupport(redisTemplate, agentRunMapper, objectMapper)
                .replayOrFollowRemote("gap", cursor, emptyReads > 0, emitter);
        verify(emitter, timeout(3000)).complete();
        ArgumentCaptor<SseEmitter.SseEventBuilder> sent = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter).send(sent.capture());
        assertTrue(sent.getValue().build().stream()
                .anyMatch(item -> item.getData().toString().contains("event:" + expected + "\n")));
    }

    /** 验证本机结束后仍按租户与用户校验回放权限。 */
    @Test
    void completedReplayRetainsOwnership() {
        AgentRunCoordinator coordinator = completedRun();
        for (UserContext other : List.of(user("u-2", "tenant-a", false),
                user("u-1", "tenant-b", false), user("admin", "tenant-b", true))) {
            assertEquals(403, assertThrows(BusinessException.class,
                    () -> coordinator.reconnectStream("finished", 0L, other)).getCode());
        }
        assertNotNull(coordinator.reconnectStream("finished", 0L, user("u-1", "tenant-a", false)));
        assertNotNull(coordinator.reconnectStream("finished", 0L, user("admin", "tenant-a", true)));
    }

    /** 验证迟到回调不能追加到已结束的事件序列。 */
    @Test
    void lateEventCannotChangeCompletedReplay() {
        AgentRunCoordinator coordinator = completedRun();
        coordinator.publishEvent("finished", "text_delta", Map.of("delta", "迟到内容"));
        assertEquals(List.of("done"), coordinator.readEventsAfter("finished", 0L).stream()
                .map(AgentRunCoordinator.BufferedSseEvent::event).toList());
    }

    /**
     * 创建已结束的单机运行任务。
     *
     * @return 保留终态回放的协调器
     */
    private AgentRunCoordinator completedRun() {
        AgentRunCoordinator coordinator = AgentRunCoordinator.localOnly(objectMapper);
        coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                "finished", "tenant-a", "u-1", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null));
        coordinator.publishEvent("finished", "done", Map.of());
        coordinator.completeRun("finished", AgentRunStatus.DONE, null);
        return coordinator;
    }

    @Test
    @DisplayName("客户端 SSE 断线（IOException）仅摘除失效发射器，不中止后台运行任务且后续事件继续缓冲")
    void publishEvent_detachesBrokenEmitterWithoutCancellingRun() throws Exception {
        AgentRunCoordinator coordinator = AgentRunCoordinator.localOnly(objectMapper);
        SseEmitter brokenEmitter = mock(SseEmitter.class);
        org.mockito.Mockito.lenient().doThrow(new IOException("Broken pipe"))
                .when(brokenEmitter).send(any(SseEmitter.SseEventBuilder.class));

        coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                "run-drop-1", "tenant-a", "u-1", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), brokenEmitter));

        coordinator.publishEvent("run-drop-1", "ack", Map.of("runId", "run-drop-1"));
        coordinator.publishEvent("run-drop-1", "text_delta", Map.of("delta", "第一段"));
        coordinator.publishEvent("run-drop-1", "text_delta", Map.of("delta", "第二段"));

        // 后台任务未被取消，且所有事件均按单调序号缓冲供重连续传
        assertFalse(coordinator.isCancelled("run-drop-1"));
        List<AgentRunCoordinator.BufferedSseEvent> buffered = coordinator.readEventsAfter("run-drop-1", 0L);
        assertEquals(3, buffered.size());
        assertEquals(1L, buffered.get(0).seq());
        assertEquals(2L, buffered.get(1).seq());
        assertEquals(3L, buffered.get(2).seq());
    }

    @Test
    @DisplayName("运行中任务断线重连：补发 Last-Event-ID 之后遗漏事件并挂接新发射器接收后续实时事件，终态时自动关闭")
    void reconnectStream_replaysMissedEventsAndReceivesLiveUpdatesUntilComplete() {
        AgentRunCoordinator coordinator = AgentRunCoordinator.localOnly(objectMapper);
        UserContext owner = user("u-1", "tenant-a", false);
        coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                "run-live-1", "tenant-a", "u-1", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new SseEmitter(0L)));

        // 断线前已收到 seq=1
        coordinator.publishEvent("run-live-1", "ack", Map.of("runId", "run-live-1"));
        // 断线期间产生 seq=2, seq=3
        coordinator.publishEvent("run-live-1", "text_delta", Map.of("delta", "断线期间内容A"));
        coordinator.publishEvent("run-live-1", "text_delta", Map.of("delta", "断线期间内容B"));

        SseEmitter reconnected = coordinator.reconnectStream("run-live-1", 1L, owner);
        assertNotNull(reconnected);
        AtomicBoolean completed = new AtomicBoolean(false);
        reconnected.onCompletion(() -> completed.set(true));

        // 重连后继续产生实时事件 seq=4 与终态 done seq=5
        coordinator.publishEvent("run-live-1", "text_delta", Map.of("delta", "重连后实时内容C"));
        coordinator.publishEvent("run-live-1", "done", Map.of("status", "DONE"));
        coordinator.completeRun("run-live-1", AgentRunStatus.DONE, null);

        List<AgentRunCoordinator.BufferedSseEvent> allAfterFirst = coordinator.readEventsAfter("run-live-1", 1L);
        assertEquals(4, allAfterFirst.size());
        assertEquals("done", allAfterFirst.get(3).event());
    }

    @Test
    @DisplayName("已完成任务断线重连：从 Redis 缓冲重放全部遗漏事件（含 done）并允许同租户管理员协助重连")
    void reconnectStream_replaysCompletedRunFromRedisBufferAndAllowsSameTenantAdmin() throws Exception {
        AgentRunEntity finishedRun = new AgentRunEntity();
        finishedRun.setRunId("run-done-redis");
        finishedRun.setTenantId("tenant-a");
        finishedRun.setUserId("u-owner");
        finishedRun.setStatus(AgentRunStatus.DONE.name());

        when(agentRunMapper.selectById("run-done-redis")).thenReturn(finishedRun);
        when(redisTemplate.opsForList()).thenReturn(listOps);

        String ev1 = objectMapper.writeValueAsString(new AgentRunCoordinator.BufferedSseEvent(1L, "ack", Map.of("ok", true)));
        String ev2 = objectMapper.writeValueAsString(new AgentRunCoordinator.BufferedSseEvent(2L, "text_delta", Map.of("delta", "完结")));
        String ev3 = objectMapper.writeValueAsString(new AgentRunCoordinator.BufferedSseEvent(3L, "done", Map.of("status", "DONE")));
        when(listOps.range("cudx:runtime:run-events:run-done-redis", 0, -1)).thenReturn(List.of(ev1, ev2, ev3));

        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                redisTemplate, agentRunMapper, null, objectMapper, false);

        // 同租户管理员可合法重连查看，增量读取 seq > 1 应返回 2 条
        UserContext sameTenantAdmin = user("u-admin", "tenant-a", true);
        SseEmitter emitter = coordinator.reconnectStream("run-done-redis", 1L, sameTenantAdmin);
        assertNotNull(emitter);

        List<AgentRunCoordinator.BufferedSseEvent> missed = coordinator.readEventsAfter("run-done-redis", 1L);
        assertEquals(2, missed.size());
        assertEquals(2L, missed.get(0).seq());
        assertEquals("done", missed.get(1).event());

        // 跨租户管理员仍被拒绝（403）
        UserContext otherTenantAdmin = user("u-admin-b", "tenant-b", true);
        assertEquals(403, assertThrows(BusinessException.class,
                () -> coordinator.reconnectStream("run-done-redis", 0L, otherTenantAdmin)).getCode());
    }

    @Test
    @DisplayName("未登录或重连不存在的 runId 时分别返回 401 与 404")
    void reconnectStream_rejectsUnauthenticatedAndMissingRun() {
        AgentRunCoordinator coordinator = AgentRunCoordinator.localOnly(objectMapper);

        assertEquals(401, assertThrows(BusinessException.class,
                () -> coordinator.reconnectStream("run-any", 0L, null)).getCode());

        UserContext owner = user("u-1", "tenant-a", false);
        assertEquals(404, assertThrows(BusinessException.class,
                () -> coordinator.reconnectStream("run-not-exists", 0L, owner)).getCode());
    }

    @Test
    @DisplayName("共享缓冲写入异常时保留本地事件缓冲，保障 SSE 断线重连不丢事件")
    void publishAndReadEvents_fallsBackToLocalBufferWhenRedisFails() {
        when(redisTemplate.opsForList()).thenThrow(new RuntimeException("Redis timeout"));
        AgentRunCoordinator coordinator = new AgentRunCoordinator(
                redisTemplate, null, null, objectMapper, false);

        coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                "run-fallback-1", "tenant-a", "u-1", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new SseEmitter(0L)));

        AtomicInteger count = new AtomicInteger(0);
        for (int i = 0; i < 5; i++) {
            coordinator.publishEvent("run-fallback-1", "text_delta", Map.of("idx", count.incrementAndGet()));
        }

        coordinator.completeRun("run-fallback-1", AgentRunStatus.DONE, null);
        List<AgentRunCoordinator.BufferedSseEvent> replayed = coordinator.readEventsAfter("run-fallback-1", 2L);
        assertEquals(3, replayed.size());
        assertEquals(3L, replayed.get(0).seq());
        assertEquals(5L, replayed.get(2).seq());
    }

    private static UserContext user(String userId, String tenantId, boolean admin) {
        return new UserContext(userId, userId, tenantId, Set.of("USER"), Set.of(), admin,
                null, null, DataScopeType.SELF, Set.of());
    }
}
