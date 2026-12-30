package com.cudx.cloud.runtime.execution;

import com.cudx.cloud.runtime.enums.AgentSseEventType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * 单连接有界有序 SSE 投递中继。
 * <p>
 * 保证同一 SSE 连接按事件序号严格递增发送，提供慢客户端队列溢出断流保护、
 * 心跳帧发送互斥锁与终态事件排空后自动关闭能力。
 */
@Slf4j
final class OrderedEmitterRelay {

    private static final int MAX_RELAY_QUEUE_CAPACITY = 512;

    private final String runId;
    private final SseEmitter emitter;
    private final Object lock = new Object();
    private final Deque<AgentRunCoordinator.BufferedSseEvent> queue = new ArrayDeque<>();
    private final Object sendLock = new Object();
    private Runnable onDetach;
    private boolean draining;
    private boolean closeAfterDrain;
    private boolean closed;

    /**
     * 构造单连接有序投递中继，并将挂载时捕获的历史事件切片装入有界待发队列。
     *
     * @param runId           运行 ID
     * @param emitter         SSE 发射器
     * @param initialSnapshot 初始待补发事件列表
     * @param onDetach        连接摘除回调
     */
    OrderedEmitterRelay(
            String runId,
            SseEmitter emitter,
            List<AgentRunCoordinator.BufferedSseEvent> initialSnapshot,
            Runnable onDetach
    ) {
        this.runId = runId;
        this.emitter = emitter;
        this.onDetach = onDetach;
        if (initialSnapshot != null) {
            for (AgentRunCoordinator.BufferedSseEvent ev : initialSnapshot) {
                if (queue.size() < MAX_RELAY_QUEUE_CAPACITY) {
                    queue.addLast(ev);
                }
            }
        }
    }

    /**
     * 设置连接摘除回调。
     *
     * @param onDetach 连接关闭或发送失败时触发的清理逻辑
     */
    void setOnDetach(Runnable onDetach) {
        this.onDetach = onDetach;
    }

    /**
     * 将单条 SSE 事件入队；若慢客户端积压达到容量上限则主动断流保护内存，引导其断线重连。
     *
     * @param ev 待投递事件
     * @return 成功入队返回 {@code true}，已关闭或溢出断流返回 {@code false}
     */
    boolean enqueue(AgentRunCoordinator.BufferedSseEvent ev) {
        boolean overflowed = false;
        synchronized (lock) {
            if (closed) {
                return false;
            }
            if (queue.size() >= MAX_RELAY_QUEUE_CAPACITY) {
                closed = true;
                queue.clear();
                overflowed = true;
            } else {
                queue.addLast(ev);
            }
        }
        if (overflowed) {
            log.warn("慢速 SSE 客户端待发队列溢出（capacity={}），主动关闭连接以触发重连: runId={}",
                    MAX_RELAY_QUEUE_CAPACITY, runId);
            completeQuietly();
            return false;
        }
        return true;
    }

    /**
     * 标记当前中继在排空队列中已有事件后自动完成并关闭连接。
     */
    void markCloseAfterDrain() {
        synchronized (lock) {
            closeAfterDrain = true;
        }
    }

    /**
     * 立即标记中继已关闭并清空待发队列。
     */
    void markClosed() {
        synchronized (lock) {
            closed = true;
            queue.clear();
        }
    }

    /**
     * 在发送互斥锁保护下推送 SSE 心跳注释帧，防止与业务事件并发写入同一连接。
     */
    void sendHeartbeat() {
        synchronized (lock) {
            if (closed) {
                return;
            }
        }
        synchronized (sendLock) {
            try {
                emitter.send(SseEmitter.event().comment("heartbeat"));
            } catch (IOException | IllegalStateException ex) {
                markClosed();
                if (onDetach != null) {
                    onDetach.run();
                }
            }
        }
    }

    /**
     * 触发虚拟线程消费排空循环（单消费者互斥，避免同一连接并发乱序发送）。
     */
    void triggerDrain() {
        synchronized (lock) {
            if (draining || (closed && queue.isEmpty())) {
                return;
            }
            if (queue.isEmpty() && !closeAfterDrain) {
                return;
            }
            draining = true;
        }
        Thread.ofVirtual().name("agent-sse-relay-").start(this::drainLoop);
    }

    /**
     * 按先进先出顺序持续将待发队列中的事件写入 SSE 连接，发送终态事件或排空后自动收尾关闭。
     */
    private void drainLoop() {
        while (true) {
            AgentRunCoordinator.BufferedSseEvent next;
            boolean shouldComplete = false;
            synchronized (lock) {
                if (closed) {
                    draining = false;
                    return;
                }
                next = queue.pollFirst();
                if (next == null) {
                    if (closeAfterDrain) {
                        closed = true;
                        shouldComplete = true;
                    }
                    draining = false;
                }
            }
            if (shouldComplete) {
                completeQuietly();
                return;
            }
            if (next == null) {
                return;
            }
            synchronized (sendLock) {
                try {
                    emitter.send(SseEmitter.event()
                            .id(String.valueOf(next.seq()))
                            .name(next.event())
                            .data(next.data()));
                } catch (IOException | IllegalStateException ex) {
                    markClosed();
                    if (onDetach != null) {
                        onDetach.run();
                    }
                    return;
                }
            }
            if (AgentSseEventType.isTerminalEventName(next.event())) {
                markClosed();
                completeQuietly();
                return;
            }
        }
    }

    /**
     * 静默完成 SSE 连接并执行摘除回调，吞掉客户端提前断开导致的异常。
     */
    private void completeQuietly() {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // 客户端可能已先断开
        }
        if (onDetach != null) {
            onDetach.run();
        }
    }
}
