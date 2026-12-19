package com.cudx.cloud.notify.push;

import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.notify.dto.NoticePushEvent;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 站内信 SSE 实时连接注册与定向推送中心。
 * <p>
 * 维护当前服务实例上每个在线用户持有的 {@link SseEmitter} 队列，定时发送心跳保持长连接活跃，
 * 并通过单用户连接上限、原子 Map 更新与异常主动回收机制防止连接与内存泄露。
 */
@Slf4j
@Component
public class NotifySseHub {

    private static final long EMITTER_TIMEOUT_MS = 30 * 60 * 1000L;
    private static final int MAX_EMITTERS_PER_USER = 8;

    private final Map<String, Deque<SseEmitter>> userEmitters = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("cudx-notify-sse-hb-", 0).factory()
    );

    /**
     * 构造方法，启动定时心跳任务以防止网关或代理提前断开空闲 SSE 连接。
     */
    public NotifySseHub() {
        heartbeatScheduler.scheduleAtFixedRate(this::sendHeartbeat, 25, 25, TimeUnit.SECONDS);
    }

    /**
     * 为指定用户建立新的站内信 SSE 订阅连接。
     * <p>
     * 若同一用户并发连接数达到上限，将按 FIFO 淘汰最早的连接并主动释放其异步上下文。
     *
     * @param tenantId    租户标识
     * @param userId      用户 ID
     * @param unreadCount 当前未读消息总数
     * @return 新建的 SSE 发射器
     */
    public SseEmitter subscribe(String tenantId, String userId, long unreadCount) {
        String key = buildKey(tenantId, userId);
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);

        emitter.onCompletion(() -> removeEmitter(key, emitter));
        emitter.onTimeout(() -> closeAndRemove(key, emitter));
        emitter.onError(ex -> {
            log.debug("SSE emitter error for key={}: {}", key, ex.getMessage());
            closeAndRemove(key, emitter);
        });

        List<SseEmitter> evicted = new ArrayList<>();
        userEmitters.compute(key, (k, existing) -> {
            Deque<SseEmitter> queue = (existing != null) ? existing : new ConcurrentLinkedDeque<>();
            while (queue.size() >= MAX_EMITTERS_PER_USER) {
                SseEmitter oldest = queue.pollFirst();
                if (oldest != null) {
                    evicted.add(oldest);
                }
            }
            queue.addLast(emitter);
            return queue;
        });

        for (SseEmitter old : evicted) {
            completeQuietly(old);
        }

        try {
            emitter.send(SseEmitter.event()
                    .name("connected")
                    .data(Map.of("unreadCount", unreadCount)));
        } catch (Exception ex) {
            log.debug("Failed to send initial SSE connected event for key={}: {}", key, ex.getMessage());
            closeAndRemove(key, emitter);
        }
        return emitter;
    }

    /**
     * 向本实例上匹配目标用户的全部在线 SSE 连接推送新站内信事件。
     *
     * @param event 实时推送事件载荷
     */
    public void pushToUser(NoticePushEvent event) {
        if (event == null || event.recipientId() == null) {
            return;
        }
        String key = buildKey(event.tenantId(), event.recipientId());
        Deque<SseEmitter> emitters = userEmitters.get(key);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name("notice")
                        .data(event));
            } catch (Exception ex) {
                log.debug("Failed to push SSE notice to key={}, closing emitter: {}", key, ex.getMessage());
                closeAndRemove(key, emitter);
            }
        }
    }

    /**
     * 向所有活跃连接发送轻量心跳注释帧，顺带清理已失效连接。
     * 外层兜底捕获全部异常，防止 {@link ScheduledExecutorService} 因未捕获异常静默终止调度。
     */
    private void sendHeartbeat() {
        try {
            for (Map.Entry<String, Deque<SseEmitter>> entry : userEmitters.entrySet()) {
                String key = entry.getKey();
                for (SseEmitter emitter : entry.getValue()) {
                    try {
                        emitter.send(SseEmitter.event().comment("ping"));
                    } catch (Exception ex) {
                        log.debug("SSE heartbeat failed for key={}, closing emitter: {}", key, ex.getMessage());
                        closeAndRemove(key, emitter);
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Unexpected error during SSE heartbeat sweep: {}", ex.getMessage(), ex);
        }
    }

    /**
     * 先从注册表中原子移除指定连接，再主动关闭以释放底层 Servlet 异步上下文。
     *
     * @param key     用户连接键
     * @param emitter 待移除并关闭的连接实例
     */
    private void closeAndRemove(String key, SseEmitter emitter) {
        removeEmitter(key, emitter);
        completeQuietly(emitter);
    }

    /**
     * 原子移除指定连接，并在队列为空时同步清理用户键，避免与 {@link #subscribe} 发生并发竞态。
     *
     * @param key     用户连接键
     * @param emitter 待移除的连接实例
     */
    private void removeEmitter(String key, SseEmitter emitter) {
        userEmitters.computeIfPresent(key, (k, queue) -> {
            queue.remove(emitter);
            return queue.isEmpty() ? null : queue;
        });
    }

    /**
     * 静默完成指定连接，忽略已关闭或断连场景下的常规异常。
     *
     * @param emitter 待关闭的 SSE 连接
     */
    private void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ex) {
            log.debug("Failed to complete SSE emitter quietly: {}", ex.getMessage());
        }
    }

    /**
     * 拼装租户隔离的用户连接键。
     *
     * @param tenantId 租户标识
     * @param userId   用户 ID
     * @return 复合连接键
     */
    private String buildKey(String tenantId, String userId) {
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
        return effectiveTenant + ":" + userId;
    }

    /**
     * 停机时释放心跳调度器并关闭全部活跃 SSE 连接。
     */
    @PreDestroy
    public void destroy() {
        heartbeatScheduler.shutdownNow();
        for (Deque<SseEmitter> emitters : userEmitters.values()) {
            for (SseEmitter emitter : emitters) {
                completeQuietly(emitter);
            }
        }
        userEmitters.clear();
    }
}
