package com.cudx.cloud.runtime.execution;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Agent 僵尸运行任务启动扫尾与周期性超时巡检恢复器。
 * <p>
 * 当服务重启、OOM 或节点异常下线时，自动将超时无心跳的 {@code RUNNING} 任务与 {@code STREAMING} 消息
 * 安全收敛为 {@code ERROR} 终态并释放会话锁。
 */
@Slf4j
@Component
public class AgentRunRecoveryScheduler {

    private static final Duration STALE_HEARTBEAT_THRESHOLD = Duration.ofSeconds(90);

    private final AgentRunCoordinator coordinator;

    /**
     * 构造运行任务巡检恢复器。
     *
     * @param coordinator Agent 运行态协同器
     */
    public AgentRunRecoveryScheduler(AgentRunCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    /** 应用启动就绪后执行一次遗留僵尸任务扫尾。 */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        try {
            coordinator.recoverStaleRuns(STALE_HEARTBEAT_THRESHOLD);
        } catch (Exception ex) {
            log.warn("Startup stale agent run recovery failed: {}", ex.getMessage());
        }
    }

    /** 每 60 秒巡检一次超时无心跳的运行任务。 */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void recoverPeriodically() {
        try {
            coordinator.recoverStaleRuns(STALE_HEARTBEAT_THRESHOLD);
        } catch (Exception ex) {
            log.warn("Periodic stale agent run recovery failed: {}", ex.getMessage());
        }
    }
}
