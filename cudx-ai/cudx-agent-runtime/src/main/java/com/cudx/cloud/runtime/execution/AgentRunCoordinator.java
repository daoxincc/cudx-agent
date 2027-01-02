package com.cudx.cloud.runtime.execution;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.runtime.entity.AgentRunEntity;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.runtime.mapper.AgentRunMapper;
import com.cudx.cloud.runtime.mapper.ChatMessageMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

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

    /** 检查归属与释放必须原子执行，避免旧任务删除已被接管的锁。 */
    private static final RedisScript<Long> RELEASE_SESSION_LOCK = RedisScript.of("""
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            end
            return 0
            """, Long.class);

    /** 仅允许当前任务延长自己的租约。 */
    private static final RedisScript<Long> RENEW_SESSION_LOCK = RedisScript.of("""
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('pexpire', KEYS[1], ARGV[2])
            end
            return 0
            """, Long.class);

    private static final Duration SESSION_LOCK_TTL = Duration.ofMinutes(11);
    private static final Duration CANCEL_FLAG_TTL = Duration.ofMinutes(10);
    private static final long HEARTBEAT_INTERVAL_SECONDS = 15L;
    private static final long REDIS_DRAIN_TIMEOUT_MS = 3_000L;

    private final String nodeId = "node-" + UUID.randomUUID().toString().substring(0, 8);
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AgentRunEventBufferSupport eventBufferSupport;
    private final AgentRunPersistenceSupport persistenceSupport;

    /** 本机活跃运行态映射（支持多 SSE 订阅者与全阶段取消中断）。 */
    private final Map<String, LocalRunState> localRuns = new ConcurrentHashMap<>();

    /** 本机运行任务始终占用的会话锁，保证连接状态切换时仍然互斥。 */
    private final Map<String, String> localSessionLocks = new ConcurrentHashMap<>();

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
     * @param redisProvider     Redis 模板提供者（单测无 Redis 时可为空）
     * @param runMapperProvider 运行任务 Mapper 提供者（单测时可为空）
     * @param msgMapperProvider 消息 Mapper 提供者（单测时可为空）
     * @param objectMapper      JSON 序列化器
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
        this.objectMapper = objectMapper;
        this.eventBufferSupport = new AgentRunEventBufferSupport(redisTemplate, agentRunMapper, objectMapper);
        this.persistenceSupport = new AgentRunPersistenceSupport(agentRunMapper, chatMessageMapper);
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

    /**
     * 容器销毁时优雅关闭心跳调度器。
     */
    @PreDestroy
    public void shutdown() {
        heartbeatScheduler.shutdownNow();
    }

    /**
     * 新建运行任务注册命令对象。
     *
     * @param runId          运行 ID
     * @param tenantId       租户 ID
     * @param userId         用户 ID
     * @param sessionId      会话 ID
     * @param userMsgId      用户消息 ID
     * @param assistantMsgId 助手消息 ID
     * @param initialEmitter 初始 SSE 发射器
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
     *
     * @param seq   单调递增事件序号
     * @param event SSE 事件名称
     * @param data  事件负载数据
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
        String key = AgentRunEventBufferSupport.sessionLockKey(tenantId, sessionId);
        // 先占用本机槽位，避免连接中断或恢复时两套互斥机制各放行一次。
        String existing = localSessionLocks.putIfAbsent(key, runId);
        if (existing != null) {
            // 当前会话正在生成回复，请等待完成后再发送新消息
            throw BusinessException.of(RuntimeErrorCode.SESSION_GENERATING_CONFLICT);
        }
        if (redisTemplate == null) {
            return;
        }
        Boolean locked;
        try {
            locked = redisTemplate.opsForValue().setIfAbsent(key, runId, SESSION_LOCK_TTL);
        } catch (Exception ex) {
            // 共享存储异常时保留本机锁，仍按既有策略提供单实例服务。
            log.warn("会话共享锁不可用，保留本机互斥锁: sessionId={}", sessionId, ex);
            return;
        }
        if (!Boolean.TRUE.equals(locked)) {
            // 远端已持锁，本次预占必须撤销，以便后续请求重试。
            localSessionLocks.remove(key, runId);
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
        String key = AgentRunEventBufferSupport.sessionLockKey(tenantId, sessionId);
        localSessionLocks.remove(key, runId);
        if (redisTemplate != null) {
            try {
                redisTemplate.execute(RELEASE_SESSION_LOCK, List.of(key), runId);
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
        OrderedRedisBufferWriter writer = redisTemplate != null
                ? new OrderedRedisBufferWriter(cmd.runId(), redisTemplate, objectMapper)
                : null;
        LocalRunState state = new LocalRunState(cmd, writer);
        if (cmd.initialEmitter() != null) {
            attachEmitter(state, cmd.initialEmitter(), List.of());
        }
        localRuns.put(cmd.runId(), state);
        persistenceSupport.insertRunningRecord(cmd, nodeId);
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
                return Boolean.TRUE.equals(redisTemplate.hasKey(AgentRunEventBufferSupport.cancelFlagKey(runId)));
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
            // 仅运行所属节点分配序号，忽略释放后的迟到回调。
            return;
        }
        List<OrderedEmitterRelay> relaysToPump;
        synchronized (state.eventLock) {
            if (state.terminal.get()) {
                return;
            }
            // 在串行锁内分配单调递增序号，保证本机缓冲、Redis 缓冲与多连接订阅者看到的事件顺序完全一致
            long seq = state.eventSeq.incrementAndGet();
            BufferedSseEvent record = new BufferedSseEvent(seq, event, data);
            // 维护有界滑动窗口缓冲，避免超长流式输出撑爆内存
            if (state.orderedLocalBuffer.size() >= AgentRunEventBufferSupport.MAX_BUFFERED_EVENTS) {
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
        persistenceSupport.markTerminalStatus(runId, finalStatus, errorMessage);
        if (state != null) {
            eventBufferSupport.cacheCompleted(state);
            localRuns.remove(runId, state);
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
        if (persistenceSupport.isAvailable()) {
            AgentRunEntity entity = persistenceSupport.findByRunId(runId);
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
                redisTemplate.opsForValue().set(
                        AgentRunEventBufferSupport.cancelFlagKey(runId), "1", CANCEL_FLAG_TTL);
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
        } else if (persistenceSupport.isAvailable()) {
            AgentRunEntity entity = persistenceSupport.findByRunId(runId);
            if (entity == null) {
                // 对话运行任务不存在或已过期
                throw BusinessException.of(RuntimeErrorCode.RUN_NOT_FOUND_OR_EXPIRED);
            }
            assertRunOwnership(requester, entity.getTenantId(), entity.getUserId());
            isStillRunning = AgentRunStatus.RUNNING.name().equals(entity.getStatus());
        } else {
            AgentRunEventBufferSupport.LocalReplay replay = eventBufferSupport.completedReplay(runId);
            if (replay == null) {
                // 对话运行任务不存在或已过期
                throw BusinessException.of(RuntimeErrorCode.RUN_NOT_FOUND_OR_EXPIRED);
            }
            assertRunOwnership(requester, replay.tenantId(), replay.userId());
        }

        SseEmitter emitter = new SseEmitter(AgentRunEventBufferSupport.SSE_TIMEOUT_MS);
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
                eventBufferSupport.sendResyncRequiredAndComplete(emitter, runId);
                return emitter;
            }
            if (relay != null) {
                relay.triggerDrain();
            }
            return emitter;
        }

        // 跨实例或已结束态：读取共享缓冲并按运行状态补发或追流
        eventBufferSupport.replayOrFollowRemote(runId, lastEventId, isStillRunning, emitter);
        return emitter;
    }

    /**
     * 恢复因服务重启或节点异常失联超过租约阈值的僵尸运行任务，将 {@code agent_run} 与对应 {@code chat_message}
     * 原子收敛为 {@code ERROR} 终态并释放会话锁。
     *
     * @param staleThreshold 心跳超时阈值（如 90 秒）
     * @return 本次回收的僵尸任务数量
     */
    public int recoverStaleRuns(Duration staleThreshold) {
        return persistenceSupport.recoverStaleRuns(
                staleThreshold,
                run -> releaseSessionLock(run.getTenantId(), run.getSessionId(), run.getRunId())
        );
    }

    /**
     * 读取指定运行任务在 {@code lastEventId} 之后缓冲的全部事件。
     *
     * @param runId       运行 ID
     * @param lastEventId 最后已接收序号
     * @return 待补发事件列表
     */
    public List<BufferedSseEvent> readEventsAfter(String runId, long lastEventId) {
        LocalRunState local = localRuns.get(runId);
        if (local != null) {
            synchronized (local.eventLock) {
                return local.orderedLocalBuffer.stream().filter(event -> event.seq() > lastEventId).toList();
            }
        }
        return eventBufferSupport.readEventsAfter(runId, lastEventId);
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
            persistenceSupport.refreshHeartbeat(state.runId, now);
            // 3. 续期 Redis 会话互斥锁 TTL，防止长对话耗时超过锁租约而被其他请求并发侵入
            if (redisTemplate != null && state.sessionId != null) {
                try {
                    String key = AgentRunEventBufferSupport.sessionLockKey(state.tenantId, state.sessionId);
                    redisTemplate.execute(RENEW_SESSION_LOCK, List.of(key), state.runId,
                            Long.toString(SESSION_LOCK_TTL.toMillis()));
                } catch (Exception ex) {
                    log.debug("续期 Redis 会话互斥锁 TTL 失败: runId={}", state.runId);
                }
            }
        }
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
}
