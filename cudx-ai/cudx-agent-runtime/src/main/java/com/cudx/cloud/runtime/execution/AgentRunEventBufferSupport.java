package com.cudx.cloud.runtime.execution;

import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.entity.AgentRunEntity;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.enums.AgentSseEventType;
import com.cudx.cloud.runtime.mapper.AgentRunMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Agent 运行事件缓冲与跨实例追赶协作者。
 * <p>
 * 负责 Redis/本地事件缓冲的追加与读取、跨实例断线重连时的缓冲回放与远程追流，
 * 以及分布式运行态 Redis Key 拼装与字符串截断辅助。
 */
@Slf4j
final class AgentRunEventBufferSupport {

    /** SSE 连接超时时间（毫秒）。 */
    static final long SSE_TIMEOUT_MS = 600_000L;

    /** Redis 事件缓冲保留 TTL。 */
    static final Duration EVENT_BUFFER_TTL = Duration.ofMinutes(30);

    /** 单运行任务事件缓冲最大保留条数。 */
    static final int MAX_BUFFERED_EVENTS = 2000;

    private final StringRedisTemplate redisTemplate;
    private final AgentRunMapper agentRunMapper;
    private final ObjectMapper objectMapper;

    /** 仅缓存结束任务，活跃任务的缓冲由协调器管理。 */
    private final Cache<String, LocalReplay> completedBuffers = Caffeine.newBuilder()
            .maximumSize(256)
            .expireAfterWrite(EVENT_BUFFER_TTL)
            .build();

    /**
     * 将归属与事件作为同一条缓存记录，确保同步淘汰。
     *
     * @param tenantId 租户标识
     * @param userId 用户标识
     * @param events 已冻结的事件序列
     */
    record LocalReplay(String tenantId, String userId, List<AgentRunCoordinator.BufferedSseEvent> events) {
    }

    /**
     * 构造事件缓冲与跨实例追赶协作者。
     *
     * @param redisTemplate  Redis 模板（可为 {@code null}）
     * @param agentRunMapper 运行任务 Mapper（可为 {@code null}）
     * @param objectMapper   JSON 序列化器
     */
    AgentRunEventBufferSupport(
            StringRedisTemplate redisTemplate,
            AgentRunMapper agentRunMapper,
            ObjectMapper objectMapper
    ) {
        this.redisTemplate = redisTemplate;
        this.agentRunMapper = agentRunMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 保存终态任务的有序事件，供单机重连使用。
     *
     * @param state 已停止发布的运行状态
     */
    void cacheCompleted(LocalRunState state) {
        completedBuffers.put(state.runId, new LocalReplay(state.tenantId, state.userId,
                List.copyOf(state.orderedLocalBuffer)));
    }

    /**
     * 查找终态回放记录。
     *
     * @param runId 运行标识
     * @return 归属及事件，已淘汰时为空
     */
    LocalReplay completedReplay(String runId) {
        return completedBuffers.getIfPresent(runId);
    }

    /**
     * 读取指定运行任务当前保留在共享缓冲中的全部事件。
     *
     * @param runId 运行 ID
     * @return 缓冲的事件列表
     */
    List<AgentRunCoordinator.BufferedSseEvent> readAllBufferedEvents(String runId) {
        LocalReplay replay = completedReplay(runId);
        if (replay != null) {
            return replay.events();
        }
        List<AgentRunCoordinator.BufferedSseEvent> result = new ArrayList<>();
        if (redisTemplate != null) {
            try {
                List<String> raw = redisTemplate.opsForList().range(eventBufferKey(runId), 0, -1);
                if (raw != null && !raw.isEmpty()) {
                    for (String item : raw) {
                        result.add(objectMapper.readValue(item, AgentRunCoordinator.BufferedSseEvent.class));
                    }
                    return result;
                }
            } catch (Exception ex) {
                log.debug("从 Redis 读取 SSE 事件缓冲失败: runId={}, reason={}", runId, ex.getMessage());
            }
        }
        return List.of();
    }

    /**
     * 读取指定运行任务在 {@code lastEventId} 之后缓冲的全部事件。
     *
     * @param runId       运行 ID
     * @param lastEventId 最后已接收序号
     * @return 待补发事件列表
     */
    List<AgentRunCoordinator.BufferedSseEvent> readEventsAfter(String runId, long lastEventId) {
        List<AgentRunCoordinator.BufferedSseEvent> result = new ArrayList<>();
        for (AgentRunCoordinator.BufferedSseEvent ev : readAllBufferedEvents(runId)) {
            if (ev.seq() > lastEventId) {
                result.add(ev);
            }
        }
        return result;
    }

    /**
     * 整批校验待发送的事件，避免将有缺口的输出作为完整结果交给客户端。
     *
     * @param cursor 已接收的序号
     * @param events 待补发的有序事件
     * @return 是否需要重新加载快照
     */
    private boolean hasSequenceGap(long cursor, List<AgentRunCoordinator.BufferedSseEvent> events) {
        for (AgentRunCoordinator.BufferedSseEvent event : events) {
            if (event.seq() <= 0 || event.seq() - 1 != cursor) {
                return true;
            }
            cursor = event.seq();
        }
        return false;
    }

    /**
     * 跨实例或已结束态重连回放：校验保留窗口、补发历史缓冲并在远端仍运行时转入远程追流。
     *
     * @param runId          运行 ID
     * @param lastEventId    客户端已接收的最后一条事件序号
     * @param isStillRunning 远端运行任务当前是否仍处于运行中状态
     * @param emitter        SSE 发射器
     */
    void replayOrFollowRemote(String runId, long lastEventId, boolean isStillRunning, SseEmitter emitter) {
        List<AgentRunCoordinator.BufferedSseEvent> allBuffered = readEventsAfter(runId, lastEventId);
        if (hasSequenceGap(lastEventId, allBuffered)) {
            sendResyncRequiredAndComplete(emitter, runId);
            return;
        }
        boolean sawTerminalEvent = false;
        long cursorSeq = lastEventId;
        for (AgentRunCoordinator.BufferedSseEvent ev : allBuffered) {
            try {
                emitter.send(SseEmitter.event().id(String.valueOf(ev.seq())).name(ev.event()).data(ev.data()));
                cursorSeq = Math.max(cursorSeq, ev.seq());
                if (isTerminalEventName(ev.event())) {
                    sawTerminalEvent = true;
                }
            } catch (IOException ex) {
                log.debug("发送回放事件失败，运行标识为 {}", runId, ex);
                return;
            }
        }
        if (sawTerminalEvent) {
            emitter.complete();
            return;
        }
        if (!isStillRunning) {
            // 运行已结束但共享缓冲缺失终态事件（例如 Redis 写入失败或缓冲已过期）：通知前端拉取会话快照恢复
            sendResyncRequiredAndComplete(emitter, runId);
            return;
        }
        // 跨实例续传：本机无执行上下文但远端仍处于 RUNNING，持续订阅共享事件缓冲直至终态或客户端断开
        followRemoteRunEvents(runId, cursorSeq, emitter);
    }

    /**
     * 向客户端发送 {@code resync_required} 补偿事件并关闭当前 SSE 连接，引导前端通过快照接口恢复完整状态。
     *
     * @param emitter SSE 发射器
     * @param runId   运行 ID
     */
    void sendResyncRequiredAndComplete(SseEmitter emitter, String runId) {
        try {
            emitter.send(SseEmitter.event()
                    .name(AgentSseEventType.RESYNC_REQUIRED.eventName())
                    .data(Map.of("runId", runId, "reason", "BUFFER_EXPIRED_OR_UNAVAILABLE")));
        } catch (Exception ex) {
            log.debug("发送 resync_required 重同步事件失败: runId={}, reason={}", runId, ex.getMessage());
        }
        try {
            emitter.complete();
        } catch (Exception ex) {
            log.debug("关闭事件连接失败，运行标识为 {}", runId, ex);
        }
    }

    /**
     * 判断事件名称是否属于运行终态事件。
     *
     * @param eventName SSE 事件名称
     * @return 属于终态事件返回 {@code true}
     */
    boolean isTerminalEventName(String eventName) {
        return AgentSseEventType.isTerminalEventName(eventName);
    }

    /**
     * 跨实例断线重连追流协程：周期性轮询共享事件缓冲并转发新增事件，直至读到终态事件、远端结束或连接关闭。
     *
     * @param runId    运行 ID
     * @param startSeq 客户端已接收的起始游标序号
     * @param emitter  SSE 发射器
     */
    void followRemoteRunEvents(String runId, long startSeq, SseEmitter emitter) {
        AtomicBoolean closed = new AtomicBoolean(false);
        Runnable stop = () -> closed.set(true);
        emitter.onCompletion(stop);
        emitter.onTimeout(() -> {
            closed.set(true);
            emitter.complete();
        });
        emitter.onError(ex -> closed.set(true));

        Thread.ofVirtual().name("agent-sse-remote-follow-").start(UserContextHolder.wrap(() -> {
            long cursor = startSeq;
            long deadlineMs = System.currentTimeMillis() + SSE_TIMEOUT_MS;
            while (!closed.get() && System.currentTimeMillis() < deadlineMs) {
                List<AgentRunCoordinator.BufferedSseEvent> batch = readEventsAfter(runId, cursor);
                if (hasSequenceGap(cursor, batch)) {
                    sendResyncRequiredAndComplete(emitter, runId);
                    return;
                }
                boolean terminal = false;
                for (AgentRunCoordinator.BufferedSseEvent ev : batch) {
                    if (closed.get()) {
                        return;
                    }
                    try {
                        emitter.send(SseEmitter.event().id(String.valueOf(ev.seq())).name(ev.event()).data(ev.data()));
                        cursor = Math.max(cursor, ev.seq());
                        if (isTerminalEventName(ev.event())) {
                            terminal = true;
                        }
                    } catch (Exception ex) {
                        log.debug("发送回放事件失败，运行标识为 {}", runId, ex);
                        closed.set(true);
                        return;
                    }
                }
                if (terminal) {
                    closed.set(true);
                    try {
                        emitter.complete();
                    } catch (Exception ex) {
                        log.debug("关闭事件连接失败，运行标识为 {}", runId, ex);
                    }
                    return;
                }
                if (batch.isEmpty() && agentRunMapper != null) {
                    AgentRunEntity current;
                    try {
                        current = agentRunMapper.selectById(runId);
                    } catch (RuntimeException ex) {
                        // 保留原游标，由客户端在未收到终态的连接关闭后继续重连。
                        log.warn("查询远端运行状态失败，结束本次追流，运行标识为 {}", runId, ex);
                        break;
                    }
                    if (current == null || !AgentRunStatus.RUNNING.name().equals(current.getStatus())) {
                        // 终态前再补拉一次防止最后一条事件在状态更新前刚写入缓冲
                        boolean sawTailTerminal = false;
                        List<AgentRunCoordinator.BufferedSseEvent> tail = readEventsAfter(runId, cursor);
                        if (hasSequenceGap(cursor, tail)) {
                            sendResyncRequiredAndComplete(emitter, runId);
                            return;
                        }
                        for (AgentRunCoordinator.BufferedSseEvent ev : tail) {
                            if (closed.get()) {
                                return;
                            }
                            try {
                                emitter.send(SseEmitter.event()
                                        .id(String.valueOf(ev.seq()))
                                        .name(ev.event())
                                        .data(ev.data()));
                                cursor = Math.max(cursor, ev.seq());
                                if (isTerminalEventName(ev.event())) {
                                    sawTailTerminal = true;
                                }
                            } catch (Exception ex) {
                                log.debug("发送回放事件失败，运行标识为 {}", runId, ex);
                                closed.set(true);
                                return;
                            }
                        }
                        closed.set(true);
                        if (!sawTailTerminal) {
                            // DB 已进入终态但共享缓冲未读到终态事件（如原节点 Redis 写入失败/超时），通知前端转快照恢复
                            sendResyncRequiredAndComplete(emitter, runId);
                        } else {
                            try {
                                emitter.complete();
                            } catch (Exception ex) {
                                log.debug("关闭事件连接失败，运行标识为 {}", runId, ex);
                            }
                        }
                        return;
                    }
                }
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    closed.set(true);
                    return;
                }
            }
            if (closed.compareAndSet(false, true)) {
                try {
                    emitter.complete();
                } catch (Exception ex) {
                    log.debug("关闭事件连接失败，运行标识为 {}", runId, ex);
                }
            }
        }));
    }

    /**
     * 构造会话互斥锁的 Redis 键名。
     *
     * @param tenantId  租户 ID
     * @param sessionId 会话 ID
     * @return Redis 锁键名
     */
    static String sessionLockKey(String tenantId, UUID sessionId) {
        return "cudx:runtime:session-lock:" + tenantId + ":" + sessionId;
    }

    /**
     * 构造运行事件缓冲列表的 Redis 键名。
     *
     * @param runId 运行 ID
     * @return Redis 事件缓冲键名
     */
    static String eventBufferKey(String runId) {
        return "cudx:runtime:run-events:" + runId;
    }

    /**
     * 构造跨节点取消标记的 Redis 键名。
     *
     * @param runId 运行 ID
     * @return Redis 取消标记键名
     */
    static String cancelFlagKey(String runId) {
        return "cudx:runtime:run-cancelled:" + runId;
    }

    /**
     * 按最大长度截断字符串，超出部分直接裁剪。
     *
     * @param s      原始字符串
     * @param maxLen 允许的最大长度
     * @return 截断后的字符串
     */
    static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen);
    }
}
