package com.cudx.cloud.notify.push;

import com.cudx.cloud.notify.dto.NoticePushEvent;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 站内信 SSE 实时连接注册与定向推送中心。
 * <p>
 * 维护当前服务实例上每个在线用户持有的 {@link SseEmitter} 集合，定时发送心跳保持长连接活跃。
 */
@Slf4j
@Component
public class NotifySseHub {

    private static final long EMITTER_TIMEOUT_MS = 30 * 60 * 1000L;

    private final Map<String, Set<SseEmitter>> userEmitters = new ConcurrentHashMap<>();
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
     *
     * @param tenantId    租户标识
     * @param userId      用户 ID
     * @param unreadCount 当前未读消息总数
     * @return 新建的 SSE 发射器
     */
    public SseEmitter subscribe(String tenantId, String userId, long unreadCount) {
        String key = buildKey(tenantId, userId);
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        Set<SseEmitter> set = userEmitters.computeIfAbsent(key, k -> new CopyOnWriteArraySet<>());
        set.add(emitter);

        Runnable cleanup = () -> removeEmitter(key, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        try {
            emitter.send(SseEmitter.event()
                    .name("connected")
                    .data(Map.of("unreadCount", unreadCount)));
        } catch (IOException ex) {
            removeEmitter(key, emitter);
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
        Set<SseEmitter> emitters = userEmitters.get(key);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name("notice")
                        .data(event));
            } catch (IOException | IllegalStateException ex) {
                removeEmitter(key, emitter);
            }
        }
    }

    /**
     * 向所有活跃连接发送轻量心跳注释帧，顺带清理已失效连接。
     */
    private void sendHeartbeat() {
        for (Map.Entry<String, Set<SseEmitter>> entry : userEmitters.entrySet()) {
            String key = entry.getKey();
            for (SseEmitter emitter : entry.getValue()) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (IOException | IllegalStateException ex) {
                    removeEmitter(key, emitter);
                }
            }
        }
    }

    /**
     * 移除指定连接并在集合为空时清理用户键。
     *
     * @param key     用户连接键
     * @param emitter 待移除的连接实例
     */
    private void removeEmitter(String key, SseEmitter emitter) {
        Set<SseEmitter> emitters = userEmitters.get(key);
        if (emitters != null) {
            emitters.remove(emitter);
            if (emitters.isEmpty()) {
                userEmitters.remove(key, emitters);
            }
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
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? "default" : tenantId;
        return effectiveTenant + ":" + userId;
    }

    /**
     * 停机时释放心跳调度器并关闭全部活跃 SSE 连接。
     */
    @PreDestroy
    public void destroy() {
        heartbeatScheduler.shutdownNow();
        for (Set<SseEmitter> emitters : userEmitters.values()) {
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.complete();
                } catch (Exception ex) {
                    log.debug("Failed to complete SSE emitter during shutdown: {}", ex.getMessage());
                }
            }
        }
        userEmitters.clear();
    }
}
