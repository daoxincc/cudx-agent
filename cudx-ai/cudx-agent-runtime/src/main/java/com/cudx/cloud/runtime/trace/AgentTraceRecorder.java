package com.cudx.cloud.runtime.trace;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.constant.TraceConstants;
import com.cudx.cloud.runtime.entity.AgentTraceRunEntity;
import com.cudx.cloud.runtime.entity.AgentTraceSpanEntity;
import com.cudx.cloud.runtime.enums.TraceSourceScene;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.mapper.AgentTraceRunMapper;
import com.cudx.cloud.runtime.mapper.AgentTraceSpanMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Agent 全链路可观测性异步批量采集器。
 * <p>
 * 所有 Run 汇总与层级化 Span 写入均通过有界内存队列投递至独立命名的虚拟线程批量落库，
 * 严禁阻塞 SSE 流式输出主链路；进程关闭时通过 {@link PreDestroy} 优雅排空未落库事件。
 */
@Slf4j
@Component
public class AgentTraceRecorder {

    private final AgentTraceRunMapper runMapper;
    private final AgentTraceSpanMapper spanMapper;
    private final ObjectMapper objectMapper;
    private final BlockingQueue<TraceWriteEvent> queue = new LinkedBlockingQueue<>(TraceConstants.ASYNC_QUEUE_CAPACITY);
    private final Object persistLock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Map<String, RunAccumulator> activeRuns = new ConcurrentHashMap<>();
    private Thread flushWorker;

    /**
     * Spring 自动装配构造方法。
     *
     * @param runMapperProvider  Run 表 Mapper 提供器
     * @param spanMapperProvider Span 表 Mapper 提供器
     * @param objectMapper       Jackson 3 序列化器
     */
    @Autowired
    public AgentTraceRecorder(
            ObjectProvider<AgentTraceRunMapper> runMapperProvider,
            ObjectProvider<AgentTraceSpanMapper> spanMapperProvider,
            ObjectMapper objectMapper
    ) {
        this.runMapper = runMapperProvider != null ? runMapperProvider.getIfAvailable() : null;
        this.spanMapper = spanMapperProvider != null ? spanMapperProvider.getIfAvailable() : null;
        this.objectMapper = objectMapper;
        if (this.runMapper != null && this.spanMapper != null) {
            startFlushWorker();
        }
    }

    /**
     * 创建不落库的空操作采集器（供单元测试直接实例化被测 Service）。
     *
     * @param objectMapper Jackson 3 序列化器
     * @return 无落库采集器
     */
    public static AgentTraceRecorder noop(ObjectMapper objectMapper) {
        return new AgentTraceRecorder(null, null, objectMapper);
    }

    /**
     * 启动异步批量落库守护虚拟线程。
     */
    private void startFlushWorker() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        this.flushWorker = Thread.ofVirtual()
                .name("cudx-trace-flusher")
                .start(this::flushLoop);
    }

    /**
     * 优雅关闭：停止接收循环并尽量排空剩余队列事件。
     */
    @PreDestroy
    public void shutdown() {
        running.set(false);
        if (flushWorker != null) {
            flushWorker.interrupt();
            try {
                flushWorker.join(2000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        drainAndPersistRemaining();
    }

    /**
     * 开启一次 Agent Run 轨迹记录。
     *
     * @param cmd Run 启动命令
     * @return 根 Span ID（供子 Span 关联 {@code parentSpanId}）
     */
    public String startRun(StartRunCommand cmd) {
        if (cmd == null || cmd.runId() == null || cmd.runId().isBlank()) {
            return null;
        }
        OffsetDateTime now = cmd.startedAt() != null ? cmd.startedAt() : OffsetDateTime.now();
        String rootSpanId = UuidV7Util.nextIdString();
        activeRuns.put(cmd.runId(), new RunAccumulator(rootSpanId));

        AgentTraceRunEntity run = new AgentTraceRunEntity();
        run.setId(UuidV7Util.nextId());
        run.setRunId(cmd.runId());
        run.setTraceId(cmd.traceId());
        run.setTenantId(cmd.tenantId());
        run.setOrgId(cmd.orgId());
        run.setUserId(cmd.userId());
        run.setUsername(cmd.username());
        run.setSessionId(cmd.sessionId());
        run.setSourceScene(cmd.sourceScene() != null ? cmd.sourceScene().name() : TraceSourceScene.CHAT.name());
        run.setAgentAppId(cmd.agentAppId());
        run.setAgentCode(cmd.agentCode());
        run.setAgentVersion(cmd.agentVersion());
        run.setPromptVersion(cmd.promptVersion());
        run.setModelName(cmd.modelName());
        run.setProviderType(cmd.providerType());
        run.setStatus(TraceStatus.RUNNING.name());
        run.setHasError(false);
        run.setHasHitl(false);
        run.setInputPreview(TracePayloadSanitizer.sanitizeText(cmd.userInput(), TraceConstants.MAX_PREVIEW_LENGTH));
        run.setTotalDurationMs(0L);
        run.setPromptTokens(0L);
        run.setCompletionTokens(0L);
        run.setCachedTokens(0L);
        run.setTotalTokens(0L);
        run.setEstimatedCost(BigDecimal.ZERO);
        run.setSpanCount(0);
        run.setToolCallCount(0);
        run.setToolErrorCount(0);
        run.setRagCallCount(0);
        run.setRagHitCount(0);
        run.setMetadata(TracePayloadSanitizer.toSafeJson(cmd.metadata(), objectMapper));
        run.setStartedAt(now);

        enqueue(new TraceWriteEvent.InsertRun(run));

        // 同步记入根节点 USER_INPUT Span
        recordSpan(new RecordSpanCommand(
                rootSpanId,
                null,
                cmd.runId(),
                cmd.traceId(),
                cmd.tenantId(),
                cmd.orgId(),
                TraceSpanType.USER_INPUT,
                "用户输入受理",
                TraceStatus.SUCCESS,
                now,
                now,
                0L,
                null,
                cmd.modelName(),
                cmd.promptVersion(),
                0L, 0L, 0L, BigDecimal.ZERO,
                null, false, null,
                null, null,
                Map.of("message", cmd.userInput() != null ? cmd.userInput() : ""),
                Map.of("sessionId", cmd.sessionId() != null ? cmd.sessionId() : ""),
                cmd.metadata()
        ));
        return rootSpanId;
    }

    /**
     * 获取当前活跃 Run 的根 Span ID（若未注册则返回 null）。
     *
     * @param runId 运行 ID
     * @return 根 Span ID
     */
    public String getRootSpanId(String runId) {
        RunAccumulator acc = runId != null ? activeRuns.get(runId) : null;
        return acc != null ? acc.rootSpanId : null;
    }

    /**
     * 标记一次模型推理周期开始并预分配 {@code LLM_CALL} Span ID。
     * <p>
     * 推理期间由模型通过 Function Calling 触发的 {@code RAG_RETRIEVAL}、{@code TOOL_CALL}、
     * {@code HITL_APPROVAL} 若未显式指定父节点，将自动挂载到该 {@code LLM_CALL} 下，
     * 避免瀑布图中出现“模型调用与内部工具平级”导致的视觉顺序错乱。
     *
     * @param runId 运行 ID
     * @return 预分配的 LLM Span ID（若 Run 未注册则返回 null）
     */
    public String beginLlmCall(String runId) {
        RunAccumulator acc = runId != null ? activeRuns.get(runId) : null;
        if (acc == null) {
            return null;
        }
        String llmSpanId = UuidV7Util.nextIdString();
        acc.activeLlmSpanId.set(llmSpanId);
        return llmSpanId;
    }

    /**
     * 记录一个已完成的层级化 Span 节点。
     *
     * @param cmd Span 记录命令
     * @return 生成或指定的 Span ID
     */
    public String recordSpan(RecordSpanCommand cmd) {
        if (cmd == null || cmd.runId() == null || cmd.runId().isBlank()) {
            return null;
        }
        RunAccumulator acc = activeRuns.get(cmd.runId());
        int seqNo = acc != null ? acc.nextSeq() : 0;
        String effectiveParent = resolveEffectiveParent(cmd, acc);

        if (acc != null) {
            acc.onSpanRecorded(cmd.spanType(), cmd.status(), cmd.ragHitCount());
        }

        String spanId = resolveSpanId(cmd, acc);
        if (acc != null && cmd.spanType() == TraceSpanType.LLM_CALL) {
            acc.activeLlmSpanId.compareAndSet(spanId, null);
        }
        OffsetDateTime startedAt = cmd.startedAt() != null ? cmd.startedAt() : OffsetDateTime.now();
        OffsetDateTime endedAt = cmd.endedAt() != null ? cmd.endedAt() : startedAt;
        long durationMs = cmd.durationMs() != null
                ? Math.max(0L, cmd.durationMs())
                : Math.max(0L, endedAt.toInstant().toEpochMilli() - startedAt.toInstant().toEpochMilli());

        AgentTraceSpanEntity span = new AgentTraceSpanEntity();
        span.setId(UuidV7Util.nextId());
        span.setSpanId(spanId);
        span.setParentSpanId(effectiveParent);
        span.setRunId(cmd.runId());
        span.setTraceId(cmd.traceId());
        span.setTenantId(cmd.tenantId());
        span.setOrgId(cmd.orgId());
        span.setSpanType(cmd.spanType() != null ? cmd.spanType().name() : TraceSpanType.TOOL_CALL.name());
        span.setSpanName(TracePayloadSanitizer.sanitizeText(
                cmd.spanName() != null ? cmd.spanName() : span.getSpanType(), 240));
        span.setStatus(cmd.status() != null ? cmd.status().name() : TraceStatus.SUCCESS.name());
        span.setSeqNo(seqNo);
        span.setStartedAt(startedAt);
        span.setEndedAt(endedAt);
        span.setDurationMs(durationMs);
        span.setTtftMs(cmd.ttftMs());
        span.setModelName(cmd.modelName());
        span.setPromptVersion(cmd.promptVersion());
        span.setPromptTokens(cmd.promptTokens());
        span.setCompletionTokens(cmd.completionTokens());
        span.setCachedTokens(cmd.cachedTokens());
        span.setTotalTokens(cmd.promptTokens() + cmd.completionTokens());
        span.setEstimatedCost(cmd.estimatedCost() != null ? cmd.estimatedCost() : BigDecimal.ZERO);
        span.setToolName(cmd.toolName());
        span.setIdempotentHit(cmd.idempotentHit());
        span.setRagHitCount(cmd.ragHitCount());
        span.setErrorCode(cmd.errorCode());
        span.setErrorMessage(TracePayloadSanitizer.sanitizeText(cmd.errorMessage(), TraceConstants.MAX_PREVIEW_LENGTH));
        span.setInputPayload(TracePayloadSanitizer.toSafeJson(cmd.inputPayload(), objectMapper));
        span.setOutputPayload(TracePayloadSanitizer.toSafeJson(cmd.outputPayload(), objectMapper));
        span.setMetadata(TracePayloadSanitizer.toSafeJson(cmd.metadata(), objectMapper));

        enqueue(new TraceWriteEvent.InsertSpan(span));
        return spanId;
    }

    /**
     * 结束一次 Agent Run 轨迹记录，聚合计数并异步定向局部更新 Run 汇总行。
     *
     * @param cmd Run 终态更新命令
     */
    public void finishRun(FinishRunCommand cmd) {
        if (cmd == null || cmd.runId() == null || cmd.runId().isBlank()) {
            return;
        }
        RunAccumulator acc = activeRuns.remove(cmd.runId());
        OffsetDateTime endedAt = cmd.endedAt() != null ? cmd.endedAt() : OffsetDateTime.now();
        boolean hasError = cmd.status() == TraceStatus.ERROR
                || (acc != null && acc.hasError.get());
        boolean hasHitl = acc != null && acc.hasHitl.get();
        int spanCount = acc != null ? acc.spanCount.get() : 0;
        int toolCallCount = acc != null ? acc.toolCallCount.get() : 0;
        int toolErrorCount = acc != null ? acc.toolErrorCount.get() : 0;
        int ragCallCount = acc != null ? acc.ragCallCount.get() : 0;
        int ragHitCount = acc != null ? acc.ragHitCount.get() : 0;

        enqueue(new TraceWriteEvent.FinishRun(
                cmd.runId(),
                cmd.agentCode(),
                cmd.agentVersion(),
                cmd.promptVersion(),
                cmd.modelName(),
                cmd.providerType(),
                cmd.status() != null ? cmd.status().name() : TraceStatus.SUCCESS.name(),
                TracePayloadSanitizer.sanitizeText(cmd.errorMessage(), TraceConstants.MAX_PREVIEW_LENGTH),
                hasError,
                hasHitl,
                TracePayloadSanitizer.sanitizeText(cmd.outputPreview(), TraceConstants.MAX_PREVIEW_LENGTH),
                cmd.ttftMs(),
                Math.max(0L, cmd.totalDurationMs()),
                cmd.promptTokens(),
                cmd.completionTokens(),
                cmd.cachedTokens(),
                cmd.promptTokens() + cmd.completionTokens(),
                cmd.estimatedCost() != null ? cmd.estimatedCost() : BigDecimal.ZERO,
                spanCount,
                toolCallCount,
                toolErrorCount,
                ragCallCount,
                ragHitCount,
                endedAt
        ));
    }

    /**
     * 仅用于单元测试或同步校验：主动将当前队列中的所有事件立即持久化。
     */
    public void flushNow() {
        drainAndPersistRemaining();
    }

    /**
     * 将 Trace 写入事件投递至有界异步队列；队列满时丢弃事件并告警以保护主链路。
     *
     * @param event 待持久化的轨迹写入事件
     */
    private void enqueue(TraceWriteEvent event) {
        if (runMapper == null || spanMapper == null) {
            return;
        }
        if (!queue.offer(event)) {
            log.warn("Agent Trace 异步队列已满（capacity={}），已丢弃事件以保护主链路", TraceConstants.ASYNC_QUEUE_CAPACITY);
        }
    }

    /**
     * 后台异步刷盘循环：按批次从队列拉取 Trace 事件并落库。
     */
    private void flushLoop() {
        List<TraceWriteEvent> batch = new ArrayList<>(TraceConstants.FLUSH_BATCH_SIZE);
        while (running.get() || !queue.isEmpty()) {
            try {
                TraceWriteEvent first = queue.poll(TraceConstants.FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                synchronized (persistLock) {
                    batch.add(first);
                    queue.drainTo(batch, TraceConstants.FLUSH_BATCH_SIZE - 1);
                    persistBatch(batch);
                    batch.clear();
                }
            } catch (InterruptedException ex) {
                if (!running.get()) {
                    break;
                }
            } catch (Exception ex) {
                log.warn("Agent Trace 异步批量落库异常，已跳过当前批次: {}", ex.getMessage());
                batch.clear();
            }
        }
    }

    /**
     * 排空队列中尚未落库的剩余 Trace 事件并同步持久化。
     */
    private void drainAndPersistRemaining() {
        if (runMapper == null || spanMapper == null) {
            return;
        }
        synchronized (persistLock) {
            List<TraceWriteEvent> remaining = new ArrayList<>();
            queue.drainTo(remaining);
            if (!remaining.isEmpty()) {
                persistBatch(remaining);
            }
        }
    }

    /**
     * 逐条持久化单个批次的 Trace 写入事件，单条失败仅告警不中断后续事件。
     *
     * @param events 待落库的事件批次
     */
    private void persistBatch(List<TraceWriteEvent> events) {
        for (TraceWriteEvent event : events) {
            try {
                if (event instanceof TraceWriteEvent.InsertRun ins) {
                    runMapper.insert(ins.entity());
                } else if (event instanceof TraceWriteEvent.InsertSpan span) {
                    spanMapper.insert(span.entity());
                } else if (event instanceof TraceWriteEvent.FinishRun fin) {
                    applyFinishRunUpdate(fin);
                }
            } catch (Exception ex) {
                log.warn("Agent Trace 单条事件持久化失败（不影响主业务）: type={}, reason={}",
                        event.getClass().getSimpleName(), ex.getMessage());
            }
        }
    }

    /**
     * 执行 Run 终态汇总字段的定向局部更新，避免全实体覆盖。
     *
     * @param fin Run 结束汇总事件
     */
    private void applyFinishRunUpdate(TraceWriteEvent.FinishRun fin) {
        LambdaUpdateWrapper<AgentTraceRunEntity> uw = new LambdaUpdateWrapper<AgentTraceRunEntity>()
                .eq(AgentTraceRunEntity::getRunId, fin.runId())
                .set(AgentTraceRunEntity::getStatus, fin.status())
                .set(AgentTraceRunEntity::getErrorMessage, fin.errorMessage())
                .set(AgentTraceRunEntity::getHasError, fin.hasError())
                .set(AgentTraceRunEntity::getHasHitl, fin.hasHitl())
                .set(AgentTraceRunEntity::getOutputPreview, fin.outputPreview())
                .set(AgentTraceRunEntity::getTtftMs, fin.ttftMs())
                .set(AgentTraceRunEntity::getTotalDurationMs, fin.totalDurationMs())
                .set(AgentTraceRunEntity::getPromptTokens, fin.promptTokens())
                .set(AgentTraceRunEntity::getCompletionTokens, fin.completionTokens())
                .set(AgentTraceRunEntity::getCachedTokens, fin.cachedTokens())
                .set(AgentTraceRunEntity::getTotalTokens, fin.totalTokens())
                .set(AgentTraceRunEntity::getEstimatedCost, fin.estimatedCost())
                .set(AgentTraceRunEntity::getSpanCount, fin.spanCount())
                .set(AgentTraceRunEntity::getToolCallCount, fin.toolCallCount())
                .set(AgentTraceRunEntity::getToolErrorCount, fin.toolErrorCount())
                .set(AgentTraceRunEntity::getRagCallCount, fin.ragCallCount())
                .set(AgentTraceRunEntity::getRagHitCount, fin.ragHitCount())
                .set(AgentTraceRunEntity::getEndedAt, fin.endedAt())
                .set(AgentTraceRunEntity::getUpdatedAt, OffsetDateTime.now());
        if (fin.agentCode() != null && !fin.agentCode().isBlank()) {
            uw.set(AgentTraceRunEntity::getAgentCode, fin.agentCode());
        }
        if (fin.agentVersion() != null && !fin.agentVersion().isBlank()) {
            uw.set(AgentTraceRunEntity::getAgentVersion, fin.agentVersion());
        }
        if (fin.promptVersion() != null && !fin.promptVersion().isBlank()) {
            uw.set(AgentTraceRunEntity::getPromptVersion, fin.promptVersion());
        }
        if (fin.modelName() != null && !fin.modelName().isBlank()) {
            uw.set(AgentTraceRunEntity::getModelName, fin.modelName());
        }
        if (fin.providerType() != null && !fin.providerType().isBlank()) {
            uw.set(AgentTraceRunEntity::getProviderType, fin.providerType());
        }
        runMapper.update(uw);
    }

    /**
     * 解析 Span 有效父节点：模型推理期内触发的检索/工具/审批自动挂载至当前活跃 LLM_CALL。
     *
     * @param cmd Span 记录命令
     * @param acc 当前活跃 Run 的内存聚合计数器
     * @return 有效父 Span ID；根节点或无活跃 Run 时返回 {@code null}
     */
    private static String resolveEffectiveParent(RecordSpanCommand cmd, RunAccumulator acc) {
        if (cmd.parentSpanId() != null && !cmd.parentSpanId().isBlank()) {
            return cmd.parentSpanId();
        }
        if (acc == null || cmd.spanType() == TraceSpanType.USER_INPUT) {
            return null;
        }
        if (isLlmNestedSpanType(cmd.spanType())) {
            String activeLlm = acc.activeLlmSpanId.get();
            if (activeLlm != null && !activeLlm.isBlank()) {
                return activeLlm;
            }
        }
        return acc.rootSpanId;
    }

    /**
     * 解析 Span ID：LLM_CALL 若未显式传入且存在预分配 ID，则自动复用以保持父子关联一致。
     *
     * @param cmd Span 记录命令
     * @param acc 当前活跃 Run 的内存聚合计数器
     * @return 最终生效的 Span ID
     */
    private static String resolveSpanId(RecordSpanCommand cmd, RunAccumulator acc) {
        if (cmd.spanId() != null && !cmd.spanId().isBlank()) {
            return cmd.spanId();
        }
        if (acc != null && cmd.spanType() == TraceSpanType.LLM_CALL) {
            String activeLlm = acc.activeLlmSpanId.get();
            if (activeLlm != null && !activeLlm.isBlank()) {
                return activeLlm;
            }
        }
        return UuidV7Util.nextIdString();
    }

    /**
     * 判断该 Span 类型是否可能在模型推理过程中通过工具调用嵌套触发。
     *
     * @param type Span 类型
     * @return 若可嵌套在 LLM 调用下则返回 {@code true}
     */
    private static boolean isLlmNestedSpanType(TraceSpanType type) {
        return type == TraceSpanType.RAG_RETRIEVAL
                || type == TraceSpanType.TOOL_CALL
                || type == TraceSpanType.HITL_APPROVAL;
    }

    /** 活跃 Run 的内存聚合计数器（无锁原子计数）。 */
    private static final class RunAccumulator {
        private final String rootSpanId;
        private final AtomicReference<String> activeLlmSpanId = new AtomicReference<>();
        private final AtomicInteger seqCounter = new AtomicInteger(0);
        private final AtomicInteger spanCount = new AtomicInteger(0);
        private final AtomicInteger toolCallCount = new AtomicInteger(0);
        private final AtomicInteger toolErrorCount = new AtomicInteger(0);
        private final AtomicInteger ragCallCount = new AtomicInteger(0);
        private final AtomicInteger ragHitCount = new AtomicInteger(0);
        private final AtomicBoolean hasError = new AtomicBoolean(false);
        private final AtomicBoolean hasHitl = new AtomicBoolean(false);

        /**
         * 构造活跃 Run 的内存聚合计数器。
         *
         * @param rootSpanId 根节点 Span ID
         */
        private RunAccumulator(String rootSpanId) {
            this.rootSpanId = rootSpanId;
        }

        /**
         * 递增并返回当前 Run 内下一个 Span 顺序号。
         *
         * @return 单调递增的序号
         */
        private int nextSeq() {
            return seqCounter.incrementAndGet();
        }

        /**
         * 在记录一条 Span 后累加对应的总计、错误、工具调用、RAG 检索与人工审批指标。
         *
         * @param type    Span 类型
         * @param status  Span 执行状态
         * @param ragHits RAG 命中片段数（非 RAG 类型为 {@code null}）
         */
        private void onSpanRecorded(TraceSpanType type, TraceStatus status, Integer ragHits) {
            spanCount.incrementAndGet();
            if (status == TraceStatus.ERROR || status == TraceStatus.BLOCKED) {
                hasError.set(true);
            }
            if (type == TraceSpanType.TOOL_CALL) {
                toolCallCount.incrementAndGet();
                if (status == TraceStatus.ERROR || status == TraceStatus.BLOCKED) {
                    toolErrorCount.incrementAndGet();
                }
            } else if (type == TraceSpanType.RAG_RETRIEVAL) {
                ragCallCount.incrementAndGet();
                if (ragHits != null && ragHits > 0) {
                    ragHitCount.addAndGet(ragHits);
                }
            } else if (type == TraceSpanType.HITL_APPROVAL) {
                hasHitl.set(true);
            }
        }
    }

    /** 异步写入事件密封联合类型。 */
    private sealed interface TraceWriteEvent {
        record InsertRun(AgentTraceRunEntity entity) implements TraceWriteEvent {}
        record InsertSpan(AgentTraceSpanEntity entity) implements TraceWriteEvent {}
        record FinishRun(
                String runId,
                String agentCode,
                String agentVersion,
                String promptVersion,
                String modelName,
                String providerType,
                String status,
                String errorMessage,
                boolean hasError,
                boolean hasHitl,
                String outputPreview,
                Long ttftMs,
                long totalDurationMs,
                long promptTokens,
                long completionTokens,
                long cachedTokens,
                long totalTokens,
                BigDecimal estimatedCost,
                int spanCount,
                int toolCallCount,
                int toolErrorCount,
                int ragCallCount,
                int ragHitCount,
                OffsetDateTime endedAt
        ) implements TraceWriteEvent {}
    }

    /** 启动 Run 轨迹命令对象。 */
    public record StartRunCommand(
            String runId,
            String traceId,
            String tenantId,
            UUID orgId,
            String userId,
            String username,
            String sessionId,
            TraceSourceScene sourceScene,
            UUID agentAppId,
            String agentCode,
            String agentVersion,
            String promptVersion,
            String modelName,
            String providerType,
            String userInput,
            Map<String, Object> metadata,
            OffsetDateTime startedAt
    ) {}

    /** 记录层级化 Span 命令对象。 */
    public record RecordSpanCommand(
            String spanId,
            String parentSpanId,
            String runId,
            String traceId,
            String tenantId,
            UUID orgId,
            TraceSpanType spanType,
            String spanName,
            TraceStatus status,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt,
            Long durationMs,
            Long ttftMs,
            String modelName,
            String promptVersion,
            long promptTokens,
            long completionTokens,
            long cachedTokens,
            BigDecimal estimatedCost,
            String toolName,
            boolean idempotentHit,
            Integer ragHitCount,
            String errorCode,
            String errorMessage,
            Object inputPayload,
            Object outputPayload,
            Map<String, Object> metadata
    ) {}

    /** 结束 Run 轨迹汇总命令对象。 */
    public record FinishRunCommand(
            String runId,
            String agentCode,
            String agentVersion,
            String promptVersion,
            String modelName,
            String providerType,
            TraceStatus status,
            String errorMessage,
            String outputPreview,
            Long ttftMs,
            long totalDurationMs,
            long promptTokens,
            long completionTokens,
            long cachedTokens,
            BigDecimal estimatedCost,
            OffsetDateTime endedAt
    ) {}
}
