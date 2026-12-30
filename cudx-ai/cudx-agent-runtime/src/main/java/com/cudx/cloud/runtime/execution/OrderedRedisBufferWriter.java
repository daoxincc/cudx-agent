package com.cudx.cloud.runtime.execution;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 单运行任务专属的单消费者有序 Redis 事件缓冲写入器。
 * <p>
 * 确保跨实例读取到的共享事件缓冲严格按序号递增，并支持运行结束前的有限超时排空等待。
 */
@Slf4j
final class OrderedRedisBufferWriter {

    private final String runId;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Object lock = new Object();
    private final Deque<AgentRunCoordinator.BufferedSseEvent> queue = new ArrayDeque<>();
    private boolean draining;
    private boolean failed;
    private CountDownLatch drainLatch;

    /**
     * 构造指定运行任务的有序 Redis 缓冲写入器。
     *
     * @param runId         运行 ID
     * @param redisTemplate Redis 模板
     * @param objectMapper  JSON 序列化器
     */
    OrderedRedisBufferWriter(
            String runId,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper
    ) {
        this.runId = runId;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 将事件追加至有序写入队列，并在未启动消费协程时拉起单消费者虚拟线程。
     *
     * @param ev 待写入 Redis 缓冲的 SSE 事件
     */
    void enqueue(AgentRunCoordinator.BufferedSseEvent ev) {
        boolean startWorker = false;
        synchronized (lock) {
            queue.addLast(ev);
            if (!draining) {
                draining = true;
                startWorker = true;
            }
        }
        if (startWorker) {
            Thread.ofVirtual().name("agent-sse-redis-writer-").start(this::drainLoop);
        }
    }

    /**
     * 阻塞等待队列中所有事件排空至 Redis 缓冲，支持超时兜底。
     *
     * @param timeoutMs 最大等待毫秒数
     * @return 全部成功落入 Redis 返回 {@code true}，超时或写入异常返回 {@code false}
     */
    boolean awaitDrain(long timeoutMs) {
        CountDownLatch latch;
        synchronized (lock) {
            if (!draining && queue.isEmpty()) {
                return !failed;
            }
            if (drainLatch == null) {
                drainLatch = new CountDownLatch(1);
            }
            latch = drainLatch;
        }
        try {
            boolean done = latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            synchronized (lock) {
                return done && !failed;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 单消费者排空循环：严格按序号顺序写入 Redis 列表并裁剪保留窗口，队列清空后唤醒终态等待者。
     */
    private void drainLoop() {
        while (true) {
            AgentRunCoordinator.BufferedSseEvent next;
            synchronized (lock) {
                next = queue.pollFirst();
                if (next == null) {
                    draining = false;
                    if (drainLatch != null) {
                        drainLatch.countDown();
                        drainLatch = null;
                    }
                    return;
                }
            }
            try {
                String key = AgentRunEventBufferSupport.eventBufferKey(runId);
                String json = objectMapper.writeValueAsString(next);
                redisTemplate.opsForList().rightPush(key, json);
                redisTemplate.opsForList().trim(key, -AgentRunEventBufferSupport.MAX_BUFFERED_EVENTS, -1);
                redisTemplate.expire(key, AgentRunEventBufferSupport.EVENT_BUFFER_TTL);
            } catch (Exception ex) {
                synchronized (lock) {
                    failed = true;
                }
                log.warn("有序写入 Redis SSE 事件缓冲失败: runId={}, seq={}, reason={}",
                        runId, next.seq(), ex.getMessage());
            }
        }
    }
}
