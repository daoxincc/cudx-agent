package com.cudx.cloud.runtime.execution;

import reactor.core.Disposable;

import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 本机活跃运行态句柄。
 * <p>
 * 封装单次运行的身份元信息、事件发布串行锁、有序本地缓冲、多连接 SSE 投递中继集合、
 * Redis 缓冲写入器以及全阶段取消中断句柄。
 */
final class LocalRunState {

    final String runId;
    final String tenantId;
    final String userId;
    final UUID sessionId;
    final UUID assistantMsgId;
    final Object eventLock = new Object();
    final AtomicLong eventSeq = new AtomicLong(0L);
    final AtomicBoolean cancelled = new AtomicBoolean(false);
    final AtomicBoolean terminal = new AtomicBoolean(false);
    final CopyOnWriteArrayList<AgentRunCoordinator.BufferedSseEvent> orderedLocalBuffer = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<OrderedEmitterRelay> relays = new CopyOnWriteArrayList<>();
    final OrderedRedisBufferWriter redisWriter;
    volatile Thread workerThread;
    volatile Disposable disposable;
    volatile Runnable onCancelled;

    /**
     * 构造本机活跃运行态句柄。
     *
     * @param cmd         运行任务启动参数
     * @param redisWriter 有序 Redis 缓冲写入器（未启用 Redis 时为 {@code null}）
     */
    LocalRunState(
            AgentRunCoordinator.StartRunCommand cmd,
            OrderedRedisBufferWriter redisWriter
    ) {
        this.runId = cmd.runId();
        this.tenantId = cmd.tenantId();
        this.userId = cmd.userId();
        this.sessionId = cmd.sessionId();
        this.assistantMsgId = cmd.assistantMsgId();
        this.redisWriter = redisWriter;
    }
}
