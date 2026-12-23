package com.cudx.cloud.runtime.execution;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AgentRunCoordinator} 会话并发互斥、SSE 断线重放与分布式取消归属校验单元测试。
 */
class AgentRunCoordinatorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("同一会话在运行期间拒绝并发请求（409），释放锁后恢复允许")
    void sessionLock_blocksConcurrentRunsAndReleasesCleanly() {
        AgentRunCoordinator coordinator = AgentRunCoordinator.localOnly(objectMapper);
        UUID sessionId = UUID.randomUUID();

        assertDoesNotThrow(() -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-1"));
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-2"));
        assertEquals(409, conflict.getCode());

        // 错误的 runId 不能释放他人锁
        coordinator.releaseSessionLock("tenant-a", sessionId, "run-2");
        assertThrows(BusinessException.class,
                () -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-3"));

        // 正确 runId 释放后恢复可用
        coordinator.releaseSessionLock("tenant-a", sessionId, "run-1");
        assertDoesNotThrow(() -> coordinator.acquireSessionLock("tenant-a", sessionId, "run-3"));
    }

    @Test
    @DisplayName("发布事件后支持按 Last-Event-ID 精准补发遗漏事件，且断线重连强校验归属权")
    void publishAndReconnect_replaysMissedEventsAndEnforcesOwnership() {
        AgentRunCoordinator coordinator = AgentRunCoordinator.localOnly(objectMapper);
        UUID sessionId = UUID.randomUUID();
        coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                "run-100", "tenant-a", "u-1", sessionId, UUID.randomUUID(), UUID.randomUUID(), new SseEmitter(0L)));

        coordinator.publishEvent("run-100", "ack", Map.of("runId", "run-100"));
        coordinator.publishEvent("run-100", "text_delta", Map.of("delta", "你好"));
        coordinator.publishEvent("run-100", "text_delta", Map.of("delta", "世界"));

        List<AgentRunCoordinator.BufferedSseEvent> missed = coordinator.readEventsAfter("run-100", 1L);
        assertEquals(2, missed.size());
        assertEquals(2L, missed.get(0).seq());
        assertEquals(3L, missed.get(1).seq());

        UserContext attacker = user("u-2", "tenant-a", false);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> coordinator.reconnectStream("run-100", 1L, attacker));
        assertEquals(403, ex.getCode());

        UserContext owner = user("u-1", "tenant-a", false);
        assertDoesNotThrow(() -> coordinator.reconnectStream("run-100", 1L, owner));
    }

    @Test
    @DisplayName("跨实例广播取消信号可立即触发本地运行任务中止回调")
    void handleRemoteCancelSignal_cancelsLocalRun() {
        AgentRunCoordinator coordinator = AgentRunCoordinator.localOnly(objectMapper);
        coordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                "run-200", "tenant-a", "u-1", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new SseEmitter(0L)));
        AtomicBoolean callbackFired = new AtomicBoolean(false);
        coordinator.bindWorkerThread("run-200", Thread.currentThread(), () -> callbackFired.set(true));

        coordinator.handleRemoteCancelSignal("run-200");
        assertTrue(coordinator.isCancelled("run-200"));
        assertTrue(callbackFired.get());
        // 清理当前测试线程的中断标志位，避免干扰后续用例
        Thread.interrupted();
    }

    private UserContext user(String userId, String tenantId, boolean admin) {
        return new UserContext(userId, userId, tenantId, Set.of("USER"), Set.of(), admin,
                null, null, DataScopeType.SELF, Set.of());
    }
}
