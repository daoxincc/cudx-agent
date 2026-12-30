package com.cudx.cloud.runtime.execution;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.runtime.entity.AgentRunEntity;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.enums.AgentSseEventType;
import com.cudx.cloud.runtime.enums.ChatMessageStatus;
import com.cudx.cloud.runtime.mapper.AgentRunMapper;
import com.cudx.cloud.runtime.mapper.ChatMessageMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Agent 分布式运行态协同器。
 * <p>
 * 负责以下生产级能力：
 * <ol>
 *     <li><b>Session 并发互斥锁</b>：防止同会话多标签页并发写入导致多轮上下文串轮；</li>
 *     <li><b>SSE 事件缓冲与断线续传</b>：为每条事件分配单调递增序号（Event ID），写入 Redis 缓冲（无 Redis 自动降级本地），
 *         支持客户端按 {@code Last-Event-ID} 断线重连无缝补发遗漏事件并续接实时流；</li>
 *     <li><b>跨实例分布式取消与全阶段中断</b>：支持本机线程中断 + Flux 释放，并通过 Redis Pub/Sub 向集群广播取消信号；</li>
 *     <li><b>SSE 心跳保活、运行租约续期与僵尸任务扫尾</b>：每 15 秒推送心跳注释帧与刷新数据库心跳时间，
 *         并在重启/巡检时将超时僵死任务收敛为 {@code ERROR} 终态。</li>
 * </ol>
 */
@Slf4j
@Component
public class AgentRunCoordinator {

    /** Redis 跨节点取消广播通道名称。 */
    public static final String REDIS_CANCEL_CHANNEL = "cudx:runtime:run-cancel";

    private static final long SSE_TIMEOUT_MS = 600_000L;
    private static final Duration SESSION_LOCK_TTL = Duration.ofMinutes(11);
    private static final Duration EVENT_BUFFER_TTL = Duration.ofMinutes(30);
    private static final Duration CANCEL_FLAG_TTL = Duration.ofMinutes(10);
    private static final int MAX_BUFFERED_EVENTS = 2000;
    private static final long HEARTBEAT_INTERVAL_SECONDS = 15L;

    private final String nodeId = "node-" + UUID.randomUUID().toString().substring(0, 8);
    private final StringRedisTemplate redisTemplate;
    private final AgentRunMapper agentRunMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final ObjectMapper objectMapper;

    /** 本机活跃运行态映射（支持多 SSE 订阅者与全阶段取消中断）。 */
    private final Map<String, LocalRunState> localRuns = new ConcurrentHashMap<>();

    /** 无 Redis 降级时的本地会话锁。 */
    private final Map<String, String> localSessionLocks = new ConcurrentHashMap<>();

    /** 无 Redis 降级时的本地事件缓冲（用于单元测试与单机无 Redis 模式）。 */
    private final Map<String, List<BufferedSseEvent>> localEventBuffers = new ConcurrentHashMap<>();

    /** 定时心跳与租约续期调度器。 */
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(
            r -> {
                Thread t = new Thread(r, "cudx-agent-run-heartbeat");
                t.setDaemon(true);
                return t;
            }
    );

    /**
     * Spring 自动装配构造方法。
     *
     * @param redisProvider       Redis 模板提供者（单测无 Redis 时可为空）
     * @param runMapperProvider   运行任务 Mapper 提供者（单测时可为空）
     * @param msgMapperProvider   消息 Mapper 提供者（单测时可为空）
     * @param objectMapper        JSON 序列化器
     */
    @Autowired
    public AgentRunCoordinator(
            ObjectProvider<StringRedisTemplate> redisProvider,
            ObjectProvider<AgentRunMapper> runMapperProvider,
            ObjectProvider<ChatMessageMapper> msgMapperProvider,
            ObjectMapper objectMapper
    ) {
        this(
                redisProvider != null ? redisProvider.getIfAvailable() : null,
                runMapperProvider != null ? runMapperProvider.getIfAvailable() : null,
                msgMapperProvider != null ? msgMapperProvider.getIfAvailable() : null,
                objectMapper,
                true
        );
    }

    /**
     * 完整构造方法（供单元测试直接实例化）。
     *
     * @param redisTemplate     Redis 模板（可为 {@code null}）
     * @param agentRunMapper    运行任务 Mapper（可为 {@code null}）
     * @param chatMessageMapper 消息 Mapper（可为 {@code null}）
     * @param objectMapper      JSON 序列化器
     * @param startHeartbeat    是否启动定时心跳线程
     */
    public AgentRunCoordinator(
            StringRedisTemplate redisTemplate,
            AgentRunMapper agentRunMapper,
            ChatMessageMapper chatMessageMapper,
            ObjectMapper objectMapper,
            boolean startHeartbeat
    ) {
        this.redisTemplate = redisTemplate;
        this.agentRunMapper = agentRunMapper;
        this.chatMessageMapper = chatMessageMapper;
        this.objectMapper = objectMapper;
        if (startHeartbeat) {
            this.heartbeatScheduler.scheduleWithFixedDelay(
                    this::tickHeartbeats,
                    HEARTBEAT_INTERVAL_SECONDS,
                    HEARTBEAT_INTERVAL_SECONDS,
                    TimeUnit.SECONDS
            );
        }
    }

    /**
     * 创建本地内存降级实例（供现有单元测试兼容使用）。
     *
     * @param objectMapper JSON 序列化器
     * @return 本地协同器实例
     */
    public static AgentRunCoordinator localOnly(ObjectMapper objectMapper) {
        return new AgentRunCoordinator(null, null, null, objectMapper, false);
    }

    /** 容器销毁时优雅关闭心跳调度器。 */
    @PreDestroy
    public void shutdown() {
        heartbeatScheduler.shutdownNow();
    }

    /**
     * 新建运行任务注册命令对象。
     */
    public record StartRunCommand(
            String runId,
            String tenantId,
            String userId,
            UUID sessionId,
            UUID userMsgId,
            UUID assistantMsgId,
            SseEmitter initialEmitter
    ) {}

    /**
     * 缓冲单条 SSE 事件结构。
     */
    public record BufferedSseEvent(long seq, String event, Object data) {}

    /**
     * 尝试获取指定会话的独占互斥锁，防止同一会话并发发送导致多轮上下文串轮。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话 ID
     * @param runId     本次运行 ID
     * @throws BusinessException 若该会话已有运行中任务则抛出 409 冲突异常
     */
    public void acquireSessionLock(String tenantId, UUID sessionId, String runId) {
        if (sessionId == null) {
            return;
        }
        String key = sessionLockKey(tenantId, sessionId);
        if (redisTemplate != null) {
            try {
                // 优先通过 Redis SET NX EX 抢占分布式会话独占锁，避免多节点并发写入同一会话
                Boolean locked = redisTemplate.opsForValue().setIfAbsent(key, runId, SESSION_LOCK_TTL);
                if (!Boolean.TRUE.equals(locked)) {
                    // 当前会话正在生成回复，请等待完成后再发送新消息
                    throw BusinessException.of(RuntimeErrorCode.SESSION_GENERATING_CONFLICT);
                }
                return;
            } catch (BusinessException ex) {
                throw ex;
            } catch (Exception ex) {
                // Redis 异常时降级至本机内存锁，保证单实例内会话互斥不失效
                log.warn("Redis 会话互斥锁不可用，降级为本地内存锁: sessionId={}, reason={}",
                        sessionId, ex.getMessage());
            }
        }
        // 本地互斥锁兜底：仅当无持有者或归属同一 runId 时放行
        String existing = localSessionLocks.putIfAbsent(key, runId);
        if (existing != null && !existing.equals(runId)) {
            // 当前会话正在生成回复，请等待完成后再发送新消息
            throw BusinessException.of(RuntimeErrorCode.SESSION_GENERATING_CONFLICT);
        }
    }

    /**
     * 释放指定会话的互斥锁（仅当锁归属于当前 runId 时释放）。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话 ID
     * @param runId     本次运行 ID
     */
    public void releaseSessionLock(String tenantId, UUID sessionId, String runId) {
        if (sessionId == null) {
            return;
        }
        String key = sessionLockKey(tenantId, sessionId);
        localSessionLocks.remove(key, runId);
        if (redisTemplate != null) {
            try {
                // 校验锁持有者归属当前 runId 后再删除，防止误删后续新任务的锁
                String holder = redisTemplate.opsForValue().get(key);
                if (runId.equals(holder)) {
                    redisTemplate.delete(key);
                }
            } catch (Exception ex) {
                log.debug("释放 Redis 会话互斥锁失败: sessionId={}, reason={}", sessionId, ex.getMessage());
            }
        }
    }

    /**
     * 注册并持久化新启动的运行任务，同时挂载初始 SSE 发射器。
     *
     * @param cmd 运行任务启动参数
     */
    public void startRun(StartRunCommand cmd) {
        LocalRunState state = new LocalRunState(
                cmd.runId(), cmd.tenantId(), cmd.userId(), cmd.sessionId(), cmd.assistantMsgId(),
                redisTemplate != null ? new OrderedRedisBufferWriter(cmd.runId()) : null);
        localEventBuffers.put(cmd.runId(), state.orderedLocalBuffer);
        if (cmd.initialEmitter() != null) {
            attachEmitter(state, cmd.initialEmitter(), List.of());
        }
        localRuns.put(cmd.runId(), state);

        if (agentRunMapper != null) {
            try {
                OffsetDateTime now = OffsetDateTime.now();
                AgentRunEntity entity = new AgentRunEntity();
                entity.setRunId(cmd.runId());
                entity.setTenantId(cmd.tenantId());
                entity.setUserId(cmd.userId());
                entity.setSessionId(cmd.sessionId());
                entity.setUserMsgId(cmd.userMsgId());
                entity.setAssistantMsgId(cmd.assistantMsgId());
                entity.setNodeId(nodeId);
                entity.setStatus(AgentRunStatus.RUNNING.name());
                entity.setHeartbeatAt(now);
                entity.setStartedAt(now);
                agentRunMapper.insert(entity);
            } catch (Exception ex) {
                log.warn("持久化 agent_run 运行记录失败: runId={}, reason={}", cmd.runId(), ex.getMessage());
            }
        }
    }

    /**
     * 绑定执行该任务的虚拟线程句柄，以便在准备阶段或阻塞工具调用阶段也能通过中断即时取消。
     *
     * @param runId        运行 ID
     * @param workerThread 虚拟线程句柄
     * @param onCancelled  取消回调（负责触发终态落库）
     */
    public void bindWorkerThread(String runId, Thread workerThread, Runnable onCancelled) {
        LocalRunState state = localRuns.get(runId);
        if (state == null) {
            return;
        }
        state.workerThread = workerThread;
        state.onCancelled = onCancelled;
        if (state.cancelled.get()) {
            triggerLocalCancel(state);
        }
    }

    /**
     * 绑定进入模型流式订阅后的 Reactor {@link Disposable} 句柄。
     *
     * @param runId      运行 ID
     * @param disposable 底层流订阅句柄
     */
    public void bindDisposable(String runId, Disposable disposable) {
        LocalRunState state = localRuns.get(runId);
        if (state == null) {
            return;
        }
        state.disposable = disposable;
        if (state.cancelled.get() && disposable != null && !disposable.isDisposed()) {
            disposable.dispose();
        }
    }

    /**
     * 判断指定任务是否已被用户请求取消（同时检查本机标记与分布式 Redis 取消标记）。
     *
     * @param runId 运行 ID
     * @return 已取消返回 {@code true}
     */
    public boolean isCancelled(String runId) {
        LocalRunState state = localRuns.get(runId);
        if (state != null && state.cancelled.get()) {
            return true;
        }
        if (redisTemplate != null) {
            try {
                return Boolean.TRUE.equals(redisTemplate.hasKey(cancelFlagKey(runId)));
            } catch (Exception ex) {
                log.debug("检查 Redis 取消标记失败: runId={}, reason={}", runId, ex.getMessage());
            }
        }
        return false;
    }

    /**
     * 发布一条带单调递增序号的 SSE 事件：在运行态串行锁内原子分配序号、写入有序缓冲并入队至各订阅者与 Redis 有序写入器。
     *
     * @param runId 运行 ID
     * @param event 事件名称
     * @param data  事件负载
     */
    public void publishEvent(String runId, String event, Object data) {
        LocalRunState state = localRuns.get(runId);
        if (state == null) {
            BufferedSseEvent record = new BufferedSseEvent(System.currentTimeMillis(), event, data);
            appendEventToBuffer(runId, record);
            return;
        }
        List<OrderedEmitterRelay> relaysToPump;
        synchronized (state.eventLock) {
            // 在串行锁内分配单调递增序号，保证本机缓冲、Redis 缓冲与多连接订阅者看到的事件顺序完全一致
            long seq = state.eventSeq.incrementAndGet();
            BufferedSseEvent record = new BufferedSseEvent(seq, event, data);
            // 维护有界滑动窗口缓冲，避免超长流式输出撑爆内存
            if (state.orderedLocalBuffer.size() >= MAX_BUFFERED_EVENTS) {
                state.orderedLocalBuffer.remove(0);
            }
            state.orderedLocalBuffer.add(record);
            if (state.redisWriter != null) {
                state.redisWriter.enqueue(record);
            }
            relaysToPump = new ArrayList<>(state.relays.size());
            for (OrderedEmitterRelay relay : state.relays) {
                if (relay.enqueue(record)) {
                    relaysToPump.add(relay);
                } else {
                    state.relays.remove(relay);
                }
            }
        }
        // 在锁外唤醒各连接异步投递泵，避免慢客户端网络 I/O 阻塞主事件发布临界区
        for (OrderedEmitterRelay relay : relaysToPump) {
            relay.triggerDrain();
        }
    }

    /**
     * 将任务收敛到终态（{@code DONE} / {@code CANCELLED} / {@code ERROR}）：
     * 先等待共享 Redis 缓冲有序写入排空（带超时兜底），再更新数据库终态并释放会话锁，
     * 同实例订阅者则在各自有序队列排空终态事件后自行关闭。
     *
     * @param runId        运行 ID
     * @param finalStatus  终态枚举
     * @param errorMessage 错误说明（可为 {@code null}）
     */
    public void completeRun(String runId, AgentRunStatus finalStatus, String errorMessage) {
        LocalRunState state = localRuns.get(runId);
        if (state != null) {
            List<OrderedEmitterRelay> relaysToDrain;
            synchronized (state.eventLock) {
                state.terminal.set(true);
                relaysToDrain = new ArrayList<>(state.relays);
                for (OrderedEmitterRelay relay : relaysToDrain) {
                    relay.markCloseAfterDrain();
                }
            }
            for (OrderedEmitterRelay relay : relaysToDrain) {
                relay.triggerDrain();
            }
            // 等待有序 Redis 缓冲写入器将终态事件落入共享缓冲（超时或失败时不阻塞 DB 终态与锁释放）
            if (state.redisWriter != null) {
                boolean drained = state.redisWriter.awaitDrain(REDIS_DRAIN_TIMEOUT_MS);
                if (!drained) {
                    log.error("结束运行前等待 Redis SSE 缓冲排空超时或失败，将继续收敛数据库终态并释放会话锁: runId={}", runId);
                }
            }
        }
        if (agentRunMapper != null) {
            try {
                agentRunMapper.update(new LambdaUpdateWrapper<AgentRunEntity>()
                        .eq(AgentRunEntity::getRunId, runId)
                        .set(AgentRunEntity::getStatus, finalStatus.name())
                        .set(AgentRunEntity::getErrorMessage, truncate(errorMessage, 1000))
                        .set(AgentRunEntity::getFinishedAt, OffsetDateTime.now()));
            } catch (Exception ex) {
                log.warn("更新 agent_run 终态失败: runId={}, status={}, reason={}",
                        runId, finalStatus, ex.getMessage());
            }
        }
        localRuns.remove(runId);
        if (state != null) {
            releaseSessionLock(state.tenantId, state.sessionId, runId);
            state.relays.clear();
        }
    }

    /**
     * 主动请求取消指定运行任务（强校验任务归属权；支持本机即时中止与多副本 Redis Pub/Sub 跨节点广播）。
     *
     * @param runId     运行 ID
     * @param requester 当前请求用户上下文
     */
    public void requestCancel(String runId, UserContext requester) {
        if (requester == null || !requester.isAuthenticated()) {
            // 未登录或会话上下文缺失
            throw BusinessException.of(RuntimeErrorCode.SESSION_CONTEXT_MISSING);
        }
        if (runId == null || runId.isBlank()) {
            return;
        }
        LocalRunState local = localRuns.get(runId);
        if (local != null) {
            assertRunOwnership(requester, local.tenantId, local.userId);
            triggerLocalCancel(local);
            return;
        }
        // 本机无记录时查 DB 校验归属权，防跨节点越权中止
        if (agentRunMapper != null) {
            AgentRunEntity entity = agentRunMapper.selectById(runId);
            if (entity == null) {
                return;
            }
            assertRunOwnership(requester, entity.getTenantId(), entity.getUserId());
            if (AgentRunStatus.valueOf(entity.getStatus()).isTerminal()) {
                return;
            }
        }
        // 写入分布式取消标记并向集群广播取消信号
        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(cancelFlagKey(runId), "1", CANCEL_FLAG_TTL);
                redisTemplate.convertAndSend(REDIS_CANCEL_CHANNEL, runId);
            } catch (Exception ex) {
                log.warn("广播跨节点取消信号失败: runId={}, reason={}", runId, ex.getMessage());
            }
        }
    }

    /**
     * 处理来自 Redis Pub/Sub 的跨实例取消广播信号。
     *
     * @param runId 广播收到的运行 ID
     */
    public void handleRemoteCancelSignal(String runId) {
        if (runId == null || runId.isBlank()) {
            return;
        }
        LocalRunState local = localRuns.get(runId.trim());
        if (local != null) {
            log.info("收到跨节点取消信号，准备中止本机运行任务: runId={}", runId);
            triggerLocalCancel(local);
        }
    }

    /**
     * 按 {@code runId} 与 {@code lastEventId} 断线重连续传 SSE 流（强校验归属权）。
     *
     * @param runId       运行 ID
     * @param lastEventId 客户端已接收的最后一条事件序号（0 表示从头重放）
     * @param requester   当前请求用户上下文
     * @return 续传 SSE 发射器
     */
    public SseEmitter reconnectStream(String runId, long lastEventId, UserContext requester) {
        if (requester == null || !requester.isAuthenticated()) {
            // 未登录或会话上下文缺失
            throw BusinessException.of(RuntimeErrorCode.SESSION_CONTEXT_MISSING);
        }
        LocalRunState local = localRuns.get(runId);
        boolean isStillRunning = false;
        if (local != null) {
            assertRunOwnership(requester, local.tenantId, local.userId);
            isStillRunning = !local.terminal.get();
        } else if (agentRunMapper != null) {
            AgentRunEntity entity = agentRunMapper.selectById(runId);
            if (entity == null) {
                // 对话运行任务不存在或已过期
                throw BusinessException.of(RuntimeErrorCode.RUN_NOT_FOUND_OR_EXPIRED);
            }
            assertRunOwnership(requester, entity.getTenantId(), entity.getUserId());
            isStillRunning = AgentRunStatus.RUNNING.name().equals(entity.getStatus());
        } else if (!localEventBuffers.containsKey(runId)) {
            // 对话运行任务不存在或已过期
            throw BusinessException.of(RuntimeErrorCode.RUN_NOT_FOUND_OR_EXPIRED);
        }

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        // 同实例活跃态：在 eventLock 临界区内原子读取有序切片并挂接 OrderedEmitterRelay，杜绝挂接间隙丢事件或乱序
        if (local != null) {
            OrderedEmitterRelay relay = null;
            boolean outOfRetention = false;
            synchronized (local.eventLock) {
                // 若缓冲窗口最旧事件序号已越过 lastEventId + 1，说明中间事件已被淘汰，需通知前端全量重同步
                if (lastEventId > 0 && !local.orderedLocalBuffer.isEmpty()
                        && local.orderedLocalBuffer.get(0).seq() > lastEventId + 1) {
                    outOfRetention = true;
                } else {
                    List<BufferedSseEvent> snapshot = new ArrayList<>();
                    for (BufferedSseEvent ev : local.orderedLocalBuffer) {
                        if (ev.seq() > lastEventId) {
                            snapshot.add(ev);
                        }
                    }
                    relay = attachEmitter(local, emitter, snapshot);
                    if (local.terminal.get()) {
                        relay.markCloseAfterDrain();
                    }
                }
            }
            if (outOfRetention) {
                sendResyncRequiredAndComplete(emitter, runId);
                return emitter;
            }
            if (relay != null) {
                relay.triggerDrain();
            }
            return emitter;
        }

        // 跨实例或已结束态：读取共享缓冲并检测是否超出缓冲保留窗口
        List<BufferedSseEvent> allBuffered = readAllBufferedEvents(runId);
        if (lastEventId > 0 && !allBuffered.isEmpty() && allBuffered.get(0).seq() > lastEventId + 1) {
            sendResyncRequiredAndComplete(emitter, runId);
            return emitter;
        }
        boolean sawTerminalEvent = false;
        long cursorSeq = lastEventId;
        for (BufferedSseEvent ev : allBuffered) {
            if (ev.seq() <= lastEventId) {
                continue;
            }
            try {
                emitter.send(SseEmitter.event().id(String.valueOf(ev.seq())).name(ev.event()).data(ev.data()));
                cursorSeq = Math.max(cursorSeq, ev.seq());
                if (isTerminalEventName(ev.event())) {
                    sawTerminalEvent = true;
                }
            } catch (IOException ex) {
                return emitter;
            }
        }
        if (sawTerminalEvent) {
            emitter.complete();
            return emitter;
        }
        if (!isStillRunning) {
            // 运行已结束但共享缓冲缺失终态事件（例如 Redis 写入失败或缓冲已过期）：通知前端拉取会话快照恢复
            sendResyncRequiredAndComplete(emitter, runId);
            return emitter;
        }
        // 跨实例续传：本机无执行上下文但远端仍处于 RUNNING，持续订阅共享事件缓冲直至终态或客户端断开
        followRemoteRunEvents(runId, cursorSeq, emitter);
        return emitter;
    }

    /**
     * 向客户端发送 {@code resync_required} 补偿事件并关闭当前 SSE 连接，引导前端通过快照接口恢复完整状态。
     *
     * @param emitter SSE 发射器
     * @param runId   运行 ID
     */
    private void sendResyncRequiredAndComplete(SseEmitter emitter, String runId) {
        try {
            emitter.send(SseEmitter.event()
                    .name(AgentSseEventType.RESYNC_REQUIRED.eventName())
                    .data(Map.of("runId", runId, "reason", "BUFFER_EXPIRED_OR_UNAVAILABLE")));
        } catch (Exception ex) {
            log.debug("发送 resync_required 重同步事件失败: runId={}, reason={}", runId, ex.getMessage());
        }
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // 客户端可能已先断开
        }
    }

    /**
     * 判断事件名称是否属于运行终态事件。
     *
     * @param eventName SSE 事件名称
     * @return 属于终态事件返回 {@code true}
     */
    private boolean isTerminalEventName(String eventName) {
        return AgentSseEventType.isTerminalEventName(eventName);
    }

    /**
     * 跨实例断线重连追流协程：周期性轮询共享事件缓冲并转发新增事件，直至读到终态事件、远端结束或连接关闭。
     *
     * @param runId    运行 ID
     * @param startSeq 客户端已接收的起始游标序号
     * @param emitter  SSE 发射器
     */
    private void followRemoteRunEvents(String runId, long startSeq, SseEmitter emitter) {
        AtomicBoolean closed = new AtomicBoolean(false);
        Runnable stop = () -> closed.set(true);
        emitter.onCompletion(stop);
        emitter.onTimeout(() -> {
            closed.set(true);
            emitter.complete();
        });
        emitter.onError(ex -> closed.set(true));

        Thread.ofVirtual().name("agent-sse-remote-follow-").start(() -> {
            long cursor = startSeq;
            long deadlineMs = System.currentTimeMillis() + SSE_TIMEOUT_MS;
            while (!closed.get() && System.currentTimeMillis() < deadlineMs) {
                List<BufferedSseEvent> batch = readEventsAfter(runId, cursor);
                boolean terminal = false;
                for (BufferedSseEvent ev : batch) {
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
                        closed.set(true);
                        return;
                    }
                }
                if (terminal) {
                    closed.set(true);
                    try {
                        emitter.complete();
                    } catch (Exception ignored) {
                        // 客户端可能已先断开
                    }
                    return;
                }
                if (batch.isEmpty() && agentRunMapper != null) {
                    AgentRunEntity current = agentRunMapper.selectById(runId);
                    if (current == null || !AgentRunStatus.RUNNING.name().equals(current.getStatus())) {
                        // 终态前再补拉一次防止最后一条事件在状态更新前刚写入缓冲
                        boolean sawTailTerminal = false;
                        List<BufferedSseEvent> tail = readEventsAfter(runId, cursor);
                        for (BufferedSseEvent ev : tail) {
                            if (closed.get()) {
                                return;
                            }
                            try {
                                emitter.send(SseEmitter.event().id(String.valueOf(ev.seq())).name(ev.event()).data(ev.data()));
                                cursor = Math.max(cursor, ev.seq());
                                if (isTerminalEventName(ev.event())) {
                                    sawTailTerminal = true;
                                }
                            } catch (Exception ex) {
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
                            } catch (Exception ignored) {
                                // 客户端可能已先断开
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
                } catch (Exception ignored) {
                    // 客户端可能已先断开
                }
            }
        });
    }

    /**
     * 恢复因服务重启或节点异常失联超过租约阈值的僵尸运行任务，将 {@code agent_run} 与对应 {@code chat_message}
     * 原子收敛为 {@code ERROR} 终态并释放会话锁。
     *
     * @param staleThreshold 心跳超时阈值（如 90 秒）
     * @return 本次回收的僵尸任务数量
     */
    public int recoverStaleRuns(Duration staleThreshold) {
        if (agentRunMapper == null) {
            return 0;
        }
        OffsetDateTime cutoff = OffsetDateTime.now().minus(staleThreshold);
        List<AgentRunEntity> staleRuns = agentRunMapper.selectList(new LambdaQueryWrapper<AgentRunEntity>()
                .eq(AgentRunEntity::getStatus, AgentRunStatus.RUNNING.name())
                .lt(AgentRunEntity::getHeartbeatAt, cutoff));
        int recovered = 0;
        for (AgentRunEntity run : staleRuns) {
            int updated = agentRunMapper.update(new LambdaUpdateWrapper<AgentRunEntity>()
                    .eq(AgentRunEntity::getRunId, run.getRunId())
                    .eq(AgentRunEntity::getStatus, AgentRunStatus.RUNNING.name())
                    .set(AgentRunEntity::getStatus, AgentRunStatus.ERROR.name())
                    .set(AgentRunEntity::getErrorMessage, "服务重启或执行超时，任务已安全终止")
                    .set(AgentRunEntity::getFinishedAt, OffsetDateTime.now()));
            if (updated > 0) {
                recovered++;
                releaseSessionLock(run.getTenantId(), run.getSessionId(), run.getRunId());
                if (chatMessageMapper != null && run.getAssistantMsgId() != null) {
                    chatMessageMapper.update(new LambdaUpdateWrapper<ChatMessageEntity>()
                            .eq(ChatMessageEntity::getId, run.getAssistantMsgId())
                            .eq(ChatMessageEntity::getStatus, ChatMessageStatus.STREAMING.name())
                            .set(ChatMessageEntity::getStatus, ChatMessageStatus.ERROR.name()));
                }
            }
        }
        if (recovered > 0) {
            log.warn("已恢复 {} 个超过 {} 秒无心跳的僵尸 RUNNING 运行任务", recovered, staleThreshold.toSeconds());
        }
        return recovered;
    }

    /**
     * 触发本机运行任务的幂等取消：依次释放模型流订阅、中断工作线程并执行终态落库回调。
     *
     * @param state 本机活跃运行态句柄
     */
    private void triggerLocalCancel(LocalRunState state) {
        if (!state.cancelled.compareAndSet(false, true)) {
            return;
        }
        Disposable disp = state.disposable;
        if (disp != null && !disp.isDisposed()) {
            disp.dispose();
        }
        Thread worker = state.workerThread;
        if (worker != null && worker.isAlive()) {
            worker.interrupt();
        }
        Runnable callback = state.onCancelled;
        if (callback != null) {
            callback.run();
        }
    }

    private static final int MAX_RELAY_QUEUE_CAPACITY = 512;
    private static final long REDIS_DRAIN_TIMEOUT_MS = 3_000L;

    /**
     * 将新的 SSE 发射器包装为有序投递中继并挂载至运行态，同时注册完成/超时/异常三重清理回调。
     *
     * @param state           本机活跃运行态句柄
     * @param emitter         SSE 发射器
     * @param initialSnapshot 挂载时需先补发的历史事件切片
     * @return 新建的有序投递中继
     */
    private OrderedEmitterRelay attachEmitter(
            LocalRunState state,
            SseEmitter emitter,
            List<BufferedSseEvent> initialSnapshot
    ) {
        OrderedEmitterRelay relay = new OrderedEmitterRelay(state.runId, emitter, initialSnapshot, () -> {});
        relay.setOnDetach(() -> state.relays.remove(relay));
        state.relays.add(relay);
        // 注册三重清理回调，确保任意断开路径均能及时摘除中继并释放队列内存
        Runnable detach = () -> {
            relay.markClosed();
            state.relays.remove(relay);
        };
        emitter.onCompletion(detach);
        emitter.onTimeout(detach);
        emitter.onError(ex -> detach.run());
        return relay;
    }

    /**
     * 定时心跳与租约续期任务：向活跃 SSE 连接推送保活帧、刷新数据库心跳时间戳并续期 Redis 会话锁 TTL。
     */
    private void tickHeartbeats() {
        OffsetDateTime now = OffsetDateTime.now();
        for (LocalRunState state : localRuns.values()) {
            if (state.terminal.get()) {
                continue;
            }
            // 1. 通过有序中继推送 SSE 心跳注释帧，防止与事件并发写同一 SseEmitter
            for (OrderedEmitterRelay relay : state.relays) {
                relay.sendHeartbeat();
            }
            // 2. 局部更新运行任务心跳时间（仅限 RUNNING 状态，避免覆盖终态）
            if (agentRunMapper != null) {
                try {
                    agentRunMapper.update(new LambdaUpdateWrapper<AgentRunEntity>()
                            .eq(AgentRunEntity::getRunId, state.runId)
                            .eq(AgentRunEntity::getStatus, AgentRunStatus.RUNNING.name())
                            .set(AgentRunEntity::getHeartbeatAt, now));
                } catch (Exception ex) {
                    log.debug("刷新 agent_run 心跳时间失败: runId={}, reason={}", state.runId, ex.getMessage());
                }
            }
            // 3. 续期 Redis 会话互斥锁 TTL，防止长对话耗时超过锁租约而被其他请求并发侵入
            if (redisTemplate != null && state.sessionId != null) {
                try {
                    redisTemplate.expire(sessionLockKey(state.tenantId, state.sessionId), SESSION_LOCK_TTL);
                } catch (Exception ex) {
                    log.debug("续期 Redis 会话互斥锁 TTL 失败: runId={}", state.runId);
                }
            }
        }
    }

    /**
     * 将单条 SSE 事件追加至共享缓冲（优先写入 Redis 列表并裁剪保留窗口，不可用时降级写入本机内存缓冲）。
     *
     * @param runId  运行 ID
     * @param record 待缓冲的 SSE 事件
     */
    private void appendEventToBuffer(String runId, BufferedSseEvent record) {
        if (redisTemplate != null) {
            try {
                String key = eventBufferKey(runId);
                String json = objectMapper.writeValueAsString(record);
                redisTemplate.opsForList().rightPush(key, json);
                redisTemplate.opsForList().trim(key, -MAX_BUFFERED_EVENTS, -1);
                redisTemplate.expire(key, EVENT_BUFFER_TTL);
                return;
            } catch (Exception ex) {
                log.debug("写入 Redis SSE 事件缓冲失败，降级使用本地缓冲: runId={}, reason={}",
                        runId, ex.getMessage());
            }
        }
        List<BufferedSseEvent> list = localEventBuffers.computeIfAbsent(runId, k -> new CopyOnWriteArrayList<>());
        if (list.size() >= MAX_BUFFERED_EVENTS) {
            list.remove(0);
        }
        list.add(record);
    }

    /**
     * 读取指定运行任务在 {@code lastEventId} 之后缓冲的全部事件。
     *
     * @param runId       运行 ID
     * @param lastEventId 最后已接收序号
     * @return 待补发事件列表
     */
    private List<BufferedSseEvent> readAllBufferedEvents(String runId) {
        List<BufferedSseEvent> result = new ArrayList<>();
        if (redisTemplate != null) {
            try {
                List<String> raw = redisTemplate.opsForList().range(eventBufferKey(runId), 0, -1);
                if (raw != null && !raw.isEmpty()) {
                    for (String item : raw) {
                        result.add(objectMapper.readValue(item, BufferedSseEvent.class));
                    }
                    return result;
                }
            } catch (Exception ex) {
                log.debug("从 Redis 读取 SSE 事件缓冲失败: runId={}, reason={}", runId, ex.getMessage());
            }
        }
        List<BufferedSseEvent> localList = localEventBuffers.get(runId);
        if (localList != null) {
            result.addAll(localList);
        }
        return result;
    }

    public List<BufferedSseEvent> readEventsAfter(String runId, long lastEventId) {
        List<BufferedSseEvent> result = new ArrayList<>();
        for (BufferedSseEvent ev : readAllBufferedEvents(runId)) {
            if (ev.seq() > lastEventId) {
                result.add(ev);
            }
        }
        return result;
    }

    /**
     * 校验请求者对指定运行任务的操作归属权（仅允许同租户任务本人或同租户管理员操作）。
     *
     * @param requester   当前请求用户上下文
     * @param runTenantId 任务所属租户 ID
     * @param runUserId   任务所属用户 ID
     */
    private void assertRunOwnership(UserContext requester, String runTenantId, String runUserId) {
        boolean sameTenant = Objects.equals(requester.tenantId(), runTenantId);
        boolean sameUser = sameTenant && Objects.equals(requester.userId(), runUserId);
        if (!sameUser && !(sameTenant && requester.admin())) {
            // 无权操作或中止其他用户的对话生成任务
            throw BusinessException.of(RuntimeErrorCode.RUN_OPERATION_FORBIDDEN);
        }
    }

    /**
     * 构造会话互斥锁的 Redis 键名。
     *
     * @param tenantId  租户 ID
     * @param sessionId 会话 ID
     * @return Redis 锁键名
     */
    private String sessionLockKey(String tenantId, UUID sessionId) {
        return "cudx:runtime:session-lock:" + tenantId + ":" + sessionId;
    }

    /**
     * 构造运行事件缓冲列表的 Redis 键名。
     *
     * @param runId 运行 ID
     * @return Redis 事件缓冲键名
     */
    private String eventBufferKey(String runId) {
        return "cudx:runtime:run-events:" + runId;
    }

    /**
     * 构造跨节点取消标记的 Redis 键名。
     *
     * @param runId 运行 ID
     * @return Redis 取消标记键名
     */
    private String cancelFlagKey(String runId) {
        return "cudx:runtime:run-cancelled:" + runId;
    }

    /**
     * 按最大长度截断字符串，超出部分直接裁剪。
     *
     * @param s      原始字符串
     * @param maxLen 允许的最大长度
     * @return 截断后的字符串
     */
    private String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen);
    }

    /** 单 emitter 有界有序投递泵：保证同一 SSE 连接按 seq 严格递增发送、队列满断开保护与终态排空后关闭。 */
    private final class OrderedEmitterRelay {
        private final String runId;
        private final SseEmitter emitter;
        private final Object lock = new Object();
        private final Deque<BufferedSseEvent> queue = new ArrayDeque<>();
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
        private OrderedEmitterRelay(
                String runId,
                SseEmitter emitter,
                List<BufferedSseEvent> initialSnapshot,
                Runnable onDetach
        ) {
            this.runId = runId;
            this.emitter = emitter;
            this.onDetach = onDetach;
            if (initialSnapshot != null) {
                for (BufferedSseEvent ev : initialSnapshot) {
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
        private void setOnDetach(Runnable onDetach) {
            this.onDetach = onDetach;
        }

        /**
         * 将单条 SSE 事件入队；若慢客户端积压达到容量上限则主动断流保护内存，引导其断线重连。
         *
         * @param ev 待投递事件
         * @return 成功入队返回 {@code true}，已关闭或溢出断流返回 {@code false}
         */
        private boolean enqueue(BufferedSseEvent ev) {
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
        private void markCloseAfterDrain() {
            synchronized (lock) {
                closeAfterDrain = true;
            }
        }

        /**
         * 立即标记中继已关闭并清空待发队列。
         */
        private void markClosed() {
            synchronized (lock) {
                closed = true;
                queue.clear();
            }
        }

        /**
         * 在发送互斥锁保护下推送 SSE 心跳注释帧，防止与业务事件并发写入同一连接。
         */
        private void sendHeartbeat() {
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
        private void triggerDrain() {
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
                BufferedSseEvent next;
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
                if (isTerminalEventName(next.event())) {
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

    /** 每个 Run 专属的单消费者有序 Redis 缓冲写入器，确保跨实例读到的缓冲严格按 seq 递增，且支持终态排空等待。 */
    private final class OrderedRedisBufferWriter {
        private final String runId;
        private final Object lock = new Object();
        private final Deque<BufferedSseEvent> queue = new ArrayDeque<>();
        private boolean draining;
        private boolean failed;
        private CountDownLatch drainLatch;

        /**
         * 构造指定运行任务的有序 Redis 缓冲写入器。
         *
         * @param runId 运行 ID
         */
        private OrderedRedisBufferWriter(String runId) {
            this.runId = runId;
        }

        /**
         * 将事件追加至有序写入队列，并在未启动消费协程时拉起单消费者虚拟线程。
         *
         * @param ev 待写入 Redis 缓冲的 SSE 事件
         */
        private void enqueue(BufferedSseEvent ev) {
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
        private boolean awaitDrain(long timeoutMs) {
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
                BufferedSseEvent next;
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
                    String key = eventBufferKey(runId);
                    String json = objectMapper.writeValueAsString(next);
                    redisTemplate.opsForList().rightPush(key, json);
                    redisTemplate.opsForList().trim(key, -MAX_BUFFERED_EVENTS, -1);
                    redisTemplate.expire(key, EVENT_BUFFER_TTL);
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

    /** 本机活跃运行态句柄。 */
    private static final class LocalRunState {
        private final String runId;
        private final String tenantId;
        private final String userId;
        private final UUID sessionId;
        private final UUID assistantMsgId;
        private final Object eventLock = new Object();
        private final AtomicLong eventSeq = new AtomicLong(0L);
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean terminal = new AtomicBoolean(false);
        private final CopyOnWriteArrayList<BufferedSseEvent> orderedLocalBuffer = new CopyOnWriteArrayList<>();
        private final CopyOnWriteArrayList<OrderedEmitterRelay> relays = new CopyOnWriteArrayList<>();
        private final OrderedRedisBufferWriter redisWriter;
        private volatile Thread workerThread;
        private volatile Disposable disposable;
        private volatile Runnable onCancelled;

        /**
         * 构造本机活跃运行态句柄。
         *
         * @param runId          运行 ID
         * @param tenantId       租户 ID
         * @param userId         用户 ID
         * @param sessionId      会话 ID
         * @param assistantMsgId 助手消息 ID
         * @param redisWriter    有序 Redis 缓冲写入器（未启用 Redis 时为 {@code null}）
         */
        private LocalRunState(
                String runId,
                String tenantId,
                String userId,
                UUID sessionId,
                UUID assistantMsgId,
                OrderedRedisBufferWriter redisWriter
        ) {
            this.runId = runId;
            this.tenantId = tenantId;
            this.userId = userId;
            this.sessionId = sessionId;
            this.assistantMsgId = assistantMsgId;
            this.redisWriter = redisWriter;
        }
    }
}
