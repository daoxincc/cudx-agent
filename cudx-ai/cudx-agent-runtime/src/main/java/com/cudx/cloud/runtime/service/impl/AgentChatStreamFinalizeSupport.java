package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.api.admin.enums.AiUsageScene;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.common.audit.AuditRiskAssessor;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.enums.AgentSseEventType;
import com.cudx.cloud.runtime.enums.ChatMessageStatus;
import com.cudx.cloud.runtime.enums.ThoughtStepType;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.execution.AgentRunCoordinator;
import com.cudx.cloud.runtime.model.LlmExecutionSupport;
import com.cudx.cloud.runtime.model.ThinkingStreamParser;
import com.cudx.cloud.runtime.security.TokenQuotaGuard;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.trace.AgentTraceRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import reactor.core.Disposable;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Agent 流式订阅与终态收敛协作者：负责模型流式分片处理、空闲超时保护、异步终态落库、计费/审计上报与 Trace 收敛。
 */
@Slf4j
final class AgentChatStreamFinalizeSupport {

    private static final Duration STREAM_CHUNK_IDLE_TIMEOUT = Duration.ofSeconds(120);
    private static final String DEFAULT_AGENT_CODE = "cudx-agent";

    private final SessionService sessionService;
    private final MemoryService memoryService;
    private final AuditReporter auditReporter;
    private final ObjectMapper objectMapper;
    private final AgentChatContextBuilder contextBuilder;
    private final TokenQuotaGuard tokenQuotaGuard;
    private final AgentRunCoordinator runCoordinator;
    private final AgentTraceRecorder traceRecorder;

    /**
     * 构造流式订阅与终态收敛协作者。
     *
     * @param sessionService  会话管理服务
     * @param memoryService   长期记忆服务
     * @param auditReporter   审计事件上报器
     * @param objectMapper    JSON 序列化器
     * @param contextBuilder  对话上下文构建器
     * @param tokenQuotaGuard Token 配额守卫
     * @param runCoordinator  运行态协同器
     * @param traceRecorder   全链路 Trace 记录器
     */
    AgentChatStreamFinalizeSupport(
            SessionService sessionService,
            MemoryService memoryService,
            AuditReporter auditReporter,
            ObjectMapper objectMapper,
            AgentChatContextBuilder contextBuilder,
            TokenQuotaGuard tokenQuotaGuard,
            AgentRunCoordinator runCoordinator,
            AgentTraceRecorder traceRecorder
    ) {
        this.sessionService = sessionService;
        this.memoryService = memoryService;
        this.auditReporter = auditReporter;
        this.objectMapper = objectMapper;
        this.contextBuilder = contextBuilder;
        this.tokenQuotaGuard = tokenQuotaGuard;
        this.runCoordinator = runCoordinator;
        this.traceRecorder = traceRecorder;
    }

    /**
     * 流式订阅阶段状态上下文。
     *
     * @param runCtx             本轮对话运行上下文
     * @param cfg                生效的模型运行期配置
     * @param effectiveAgentCode 生效的 Agent 编码
     * @param agentVersion       生效的 Agent 版本标签
     * @param memoryEnabled      是否启用长期记忆
     * @param auditPromptVersion 审计记录用 Prompt 版本标识
     * @param systemPrompt       最终发送给模型的系统提示词
     * @param userPrompt         最终发送给模型的用户提示词
     * @param llmSpanId          模型调用 Span ID
     * @param llmStartedAt       模型调用开始时间
     * @param fullText           流式正文累计缓冲区
     * @param fullThinking       流式思考内容累计缓冲区
     * @param finalized          终态幂等收敛标记
     */
    record StreamSubscribeContext(
            AgentChatServiceImpl.ChatRunContext runCtx,
            ModelRuntimeConfig cfg,
            String effectiveAgentCode,
            String agentVersion,
            boolean memoryEnabled,
            String auditPromptVersion,
            String systemPrompt,
            String userPrompt,
            String llmSpanId,
            OffsetDateTime llmStartedAt,
            StringBuilder fullText,
            StringBuilder fullThinking,
            AtomicBoolean finalized
    ) {}

    /**
     * 准备阶段提前中止或异常收敛上下文。
     *
     * @param runCtx       本轮对话运行上下文
     * @param fullText     正文累计缓冲区
     * @param fullThinking 思考内容累计缓冲区
     * @param finalized    终态幂等收敛标记
     */
    record EarlyFinalizeContext(
            AgentChatServiceImpl.ChatRunContext runCtx,
            StringBuilder fullText,
            StringBuilder fullThinking,
            AtomicBoolean finalized
    ) {}

    /**
     * 处理流式订阅前的用户主动中止：通过 CAS 保证全链路仅执行一次终态落库，并在虚拟线程异步广播 CANCELLED 事件。
     *
     * @param earlyCtx 准备阶段终态收敛上下文
     */
    void handleEarlyCancel(EarlyFinalizeContext earlyCtx) {
        if (!earlyCtx.finalized().compareAndSet(false, true)) {
            return;
        }
        AgentChatServiceImpl.ChatRunContext ctx = earlyCtx.runCtx();
        // 在独立虚拟线程异步落库与广播 CANCELLED 事件，避免阻塞取消调用方线程
        Thread.startVirtualThread(UserContextHolder.wrap(() -> {
            sessionService.updateMessage(
                    ctx.assistantMsgId(), earlyCtx.fullText().toString(), earlyCtx.fullThinking().toString(),
                    ChatMessageStatus.CANCELLED.name());
            ctx.emitThoughtStep().accept(Map.of(
                    "stepId", "llm-generate",
                    "type", ThoughtStepType.LLM.name(),
                    "title", "已中止生成",
                    "status", TraceStatus.CANCELLED.name()
            ));
            persistRichMetadataSafely(ctx.assistantMsgId(), ctx.collectedThoughtSteps(), ctx.collectedCitations());
            runCoordinator.publishEvent(
                    ctx.runId(), AgentSseEventType.CANCELLED.eventName(), Map.of("reason", "user_cancelled"));
            runCoordinator.completeRun(ctx.runId(), AgentRunStatus.CANCELLED, "用户主动中止");
            long elapsed = Math.max(0L, Instant.now().toEpochMilli() - ctx.receivedAt().toEpochMilli());
            traceRecorder.finishRun(new AgentTraceRecorder.FinishRunCommand(
                    ctx.runId(), DEFAULT_AGENT_CODE, null, ctx.req().promptKey(), null, null,
                    TraceStatus.CANCELLED, "用户主动中止", earlyCtx.fullText().toString(),
                    null, elapsed, 0L, 0L, 0L, BigDecimal.ZERO, OffsetDateTime.now()));
        }));
    }

    /**
     * 处理流式订阅前的准备阶段异常：幂等持久化错误终态、广播 SSE 错误事件并收敛 Trace。
     *
     * @param earlyCtx 准备阶段终态收敛上下文
     * @param ex       捕获的异常对象
     */
    void handleEarlyExecutionError(EarlyFinalizeContext earlyCtx, Exception ex) {
        if (!earlyCtx.finalized().compareAndSet(false, true)) {
            return;
        }
        AgentChatServiceImpl.ChatRunContext ctx = earlyCtx.runCtx();
        String errMsg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
        sessionService.updateMessage(
                ctx.assistantMsgId(), earlyCtx.fullText().toString(), earlyCtx.fullThinking().toString(),
                ChatMessageStatus.ERROR.name());
        ctx.emitThoughtStep().accept(Map.of(
                "stepId", "model-route",
                "type", ThoughtStepType.MODEL.name(),
                "title", "处理失败: " + errMsg,
                "status", TraceStatus.ERROR.name()
        ));
        persistRichMetadataSafely(ctx.assistantMsgId(), ctx.collectedThoughtSteps(), ctx.collectedCitations());
        runCoordinator.publishEvent(
                ctx.runId(), AgentSseEventType.ERROR.eventName(), Map.of("code", 500, "message", errMsg, "recoverable", true));
        runCoordinator.completeRun(ctx.runId(), AgentRunStatus.ERROR, errMsg);
        long elapsed = Math.max(0L, Instant.now().toEpochMilli() - ctx.receivedAt().toEpochMilli());
        traceRecorder.finishRun(new AgentTraceRecorder.FinishRunCommand(
                ctx.runId(), DEFAULT_AGENT_CODE, null, ctx.req().promptKey(), null, null,
                TraceStatus.ERROR, errMsg, earlyCtx.fullText().toString(),
                null, elapsed, 0L, 0L, 0L, BigDecimal.ZERO, OffsetDateTime.now()));
    }

    /**
     * 订阅模型流式响应，配置分片空闲超时，并将终态落库统一收敛至虚拟线程（绝不阻塞 Netty I/O 线程）。
     *
     * @param promptSpec Spring AI 请求规格
     * @param subCtx     流式订阅上下文
     */
    void subscribeChatStream(ChatClient.ChatClientRequestSpec promptSpec, StreamSubscribeContext subCtx) {
        AgentChatServiceImpl.ChatRunContext ctx = subCtx.runCtx();
        long llmStartMs = subCtx.llmStartedAt().toInstant().toEpochMilli();
        final long[] turnPromptTokens = {0L};
        final long[] turnCompletionTokens = {0L};
        final long[] turnCachedTokens = {0L};
        final long[] lastChunkUsageSig = {-1L, -1L, -1L};
        final long[] firstTokenLatencyMs = {-1L};
        final boolean[] thinkingStarted = {false};
        final boolean[] firstAnswerTokenReceived = {false};

        ThinkingStreamParser parser = new ThinkingStreamParser(
                thinkingDelta -> {
                    if (firstTokenLatencyMs[0] < 0) {
                        firstTokenLatencyMs[0] = Math.max(0L, System.currentTimeMillis() - llmStartMs);
                    }
                    if (!thinkingStarted[0]) {
                        thinkingStarted[0] = true;
                        ctx.emitThoughtStep().accept(Map.of(
                                "stepId", "llm-generate",
                                "type", ThoughtStepType.LLM.name(),
                                "title", "模型正在深度思考...",
                                "status", TraceStatus.RUNNING.name()
                        ));
                    }
                    subCtx.fullThinking().append(thinkingDelta);
                    runCoordinator.publishEvent(ctx.runId(), AgentSseEventType.THINKING.eventName(), Map.of("delta", thinkingDelta));
                },
                answerDelta -> {
                    if (firstTokenLatencyMs[0] < 0) {
                        firstTokenLatencyMs[0] = Math.max(0L, System.currentTimeMillis() - llmStartMs);
                    }
                    if (!firstAnswerTokenReceived[0]) {
                        firstAnswerTokenReceived[0] = true;
                        ctx.emitThoughtStep().accept(Map.of(
                                "stepId", "llm-generate",
                                "type", ThoughtStepType.LLM.name(),
                                "title", "模型正在流式输出回复...",
                                "status", TraceStatus.RUNNING.name()
                        ));
                    }
                    subCtx.fullText().append(answerDelta);
                    runCoordinator.publishEvent(ctx.runId(), AgentSseEventType.TEXT_DELTA.eventName(), Map.of("delta", answerDelta));
                }
        );

        StreamChunkAccumulator chunkAcc = new StreamChunkAccumulator(
                parser, turnPromptTokens, turnCompletionTokens, turnCachedTokens,
                lastChunkUsageSig, firstTokenLatencyMs, thinkingStarted);

        // 统一绑定流式阶段取消回调：确保 cancelRun 后刷出部分内容、落 CANCELLED 终态且不漏记已耗 Token
        runCoordinator.bindWorkerThread(ctx.runId(), Thread.currentThread(), () ->
                finalizeStreamRunAsync(subCtx, chunkAcc, AgentRunStatus.CANCELLED, "用户主动中止"));

        // 绑定分片空闲超时与三路回调，防止上游模型长时无输出导致连接僵死
        Disposable subscription = promptSpec
                .stream()
                .chatResponse()
                .timeout(STREAM_CHUNK_IDLE_TIMEOUT)
                .subscribe(
                        response -> handleStreamChunk(response, subCtx, chunkAcc),
                        err -> {
                            String errMsg = err instanceof TimeoutException
                                    ? "模型响应超时（超过 " + STREAM_CHUNK_IDLE_TIMEOUT.toSeconds() + " 秒无输出）"
                                    : (err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName());
                            log.error("流式对话执行失败: runId={}, sessionId={}, error={}",
                                    ctx.runId(), ctx.sessionId(), errMsg, err);
                            finalizeStreamRunAsync(subCtx, chunkAcc, AgentRunStatus.ERROR, errMsg);
                        },
                        () -> finalizeStreamRunAsync(subCtx, chunkAcc, AgentRunStatus.DONE, null)
                );

        // 注册底层流订阅句柄至协同器，后续取消时可直接 dispose 切断上游模型流
        runCoordinator.bindDisposable(ctx.runId(), subscription);
    }

    /**
     * 安全持久化思考链步骤与引用来源 JSONB，失败时仅记告警不影响 SSE 结束。
     *
     * @param messageId     助手消息主键 ID
     * @param stepsMap      收集到的思考链步骤映射
     * @param citationsList 收集到的引用来源列表
     */
    void persistRichMetadataSafely(
            UUID messageId,
            Map<String, Map<String, Object>> stepsMap,
            List<Object> citationsList
    ) {
        try {
            String stepsJson = objectMapper.writeValueAsString(new ArrayList<>(stepsMap.values()));
            String citationsJson = objectMapper.writeValueAsString(new ArrayList<>(citationsList));
            sessionService.saveMessageRichMetadata(messageId, stepsJson, citationsJson);
        } catch (Exception ex) {
            log.warn("持久化消息思考链与引用元数据失败: messageId={}, reason={}", messageId, ex.getMessage());
        }
    }

    /**
     * 在独立虚拟线程中幂等执行流式对话终态收敛（避免阻塞 Reactor Netty I/O 线程，且覆盖 DONE / CANCELLED / ERROR）。
     *
     * @param subCtx       流式订阅上下文
     * @param chunkAcc     流式分片与用量聚合器
     * @param status       运行终态（DONE / CANCELLED / ERROR）
     * @param errorMessage 错误或中止说明（成功时为 {@code null}）
     */
    private void finalizeStreamRunAsync(
            StreamSubscribeContext subCtx,
            StreamChunkAccumulator chunkAcc,
            AgentRunStatus status,
            String errorMessage
    ) {
        // CAS 幂等门禁：流结束、异常与用户取消并发到达时仅允许首个终态生效
        if (!subCtx.finalized().compareAndSet(false, true)) {
            return;
        }
        AgentChatServiceImpl.ChatRunContext ctx = subCtx.runCtx();
        Thread.startVirtualThread(UserContextHolder.wrap(() -> {
            UserContextHolder.set(ctx.auditUser());
            try {
                executeFinalizeRun(subCtx, chunkAcc, status, errorMessage);
            } finally {
                UserContextHolder.clear();
            }
        }));
    }

    /**
     * 执行流式对话终态收尾：刷出残余分片、持久化消息、异步记账 Token 配额、上报审计事件、广播 SSE 终态并收敛 Trace。
     *
     * @param subCtx       流式订阅上下文
     * @param chunkAcc     流式分片与用量聚合器
     * @param status       运行终态（DONE / CANCELLED / ERROR）
     * @param errorMessage 错误或中止说明（成功时为 {@code null}）
     */
    private void executeFinalizeRun(
            StreamSubscribeContext subCtx,
            StreamChunkAccumulator chunkAcc,
            AgentRunStatus status,
            String errorMessage
    ) {
        AgentChatServiceImpl.ChatRunContext ctx = subCtx.runCtx();
        chunkAcc.parser().flush();
        long durationMs = Math.max(0L, Instant.now().toEpochMilli() - ctx.receivedAt().toEpochMilli());
        long promptTk = chunkAcc.turnPromptTokens()[0];
        long completionTk = chunkAcc.turnCompletionTokens()[0];
        long cachedTk = chunkAcc.turnCachedTokens()[0];
        long totalTk = promptTk + completionTk;
        BigDecimal estCost = LlmExecutionSupport.computeEstimatedCost(subCtx.cfg(), promptTk, completionTk, cachedTk);
        Map<String, Long> turnUsage = Map.of(
                "promptTokens", promptTk,
                "completionTokens", completionTk,
                "cachedTokens", cachedTk
        );

        // 1. 持久化助手消息终态（DONE / CANCELLED / ERROR）
        ChatMessageStatus msgStatus = switch (status) {
            case DONE -> ChatMessageStatus.DONE;
            case CANCELLED -> ChatMessageStatus.CANCELLED;
            default -> ChatMessageStatus.ERROR;
        };
        if (status == AgentRunStatus.DONE) {
            sessionService.updateMessage(new SessionService.MessageUpdateCommand(
                    ctx.assistantMsgId(), subCtx.fullText().toString(),
                    subCtx.fullThinking().toString(), turnUsage, ChatMessageStatus.DONE.name()
            ));
        } else {
            sessionService.updateMessage(
                    ctx.assistantMsgId(), subCtx.fullText().toString(),
                    subCtx.fullThinking().toString(), msgStatus.name());
        }

        // 2. 无论 DONE / CANCELLED / ERROR，只要消耗了 Token 一律记账扣配额，杜绝计费逃逸
        if (totalTk > 0 || status == AgentRunStatus.DONE) {
            tokenQuotaGuard.recordUsageAsync(new TokenUsageRecordRequest(
                    ctx.tenantId(),
                    AiUsageScene.CHAT,
                    ctx.auditUser().activeOrgUuid(),
                    ctx.auditUser().activeOrgCode(),
                    ctx.actorId(),
                    ctx.actorName(),
                    "CHAT_SESSION",
                    ctx.sessionId().toString(),
                    contextBuilder.truncateTitle(ctx.req().message()),
                    ctx.runId(),
                    ctx.traceId(),
                    subCtx.cfg().modelDefinitionId(),
                    subCtx.cfg().modelName(),
                    String.valueOf(subCtx.cfg().providerType()),
                    promptTk,
                    completionTk,
                    cachedTk,
                    totalTk,
                    estCost,
                    durationMs
            ));
        }

        // 3. 统一上报 LLM_CALL 审计事件
        AuditStatus auditStatus = status == AgentRunStatus.DONE ? AuditStatus.SUCCESS : AuditStatus.FAILED;
        AuditRiskLevel riskLevel = status == AgentRunStatus.ERROR
                ? AuditRiskAssessor.max(ctx.promptRisk().level(), AuditRiskLevel.MEDIUM)
                : ctx.promptRisk().level();
        auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                ctx.tenantId(), ctx.sessionId().toString(), ctx.runId(), "llm-call",
                AgentAuditEventType.LLM_CALL.name(),
                ctx.traceId(), ctx.actorId(), ctx.actorName(), subCtx.effectiveAgentCode(),
                null, null, null, null,
                null, null, null, riskLevel,
                subCtx.cfg().displayName(), subCtx.auditPromptVersion(),
                Map.of("providerType", String.valueOf(subCtx.cfg().providerType()), "runStatus", status.name()),
                (int) promptTk, (int) completionTk, (int) totalTk,
                estCost, durationMs, auditStatus, errorMessage,
                null, null, null, null,
                ctx.promptRisk().guardrailType(), false, ctx.promptRisk().detail(),
                ctx.req().message(), subCtx.fullText().toString()
        ));

        // 4. 更新思考链终态、落库富元数据、推送 SSE 终态事件并释放运行锁
        if (status == AgentRunStatus.DONE) {
            Map<String, Long> sessionUsage = sessionService.getSessionTokenUsageInternal(ctx.sessionId());
            log.info("流式对话生成完成: runId={}, sessionId={}, durationMs={}, promptTokens={}, completionTokens={}, cachedTokens={}",
                    ctx.runId(), ctx.sessionId(), durationMs, promptTk, completionTk, cachedTk);
            ctx.emitThoughtStep().accept(Map.of(
                    "stepId", "llm-generate",
                    "type", ThoughtStepType.LLM.name(),
                    "title", String.format("回复生成完成（耗时 %.1fs）", durationMs / 1000.0),
                    "status", TraceStatus.SUCCESS.name()
            ));
            persistRichMetadataSafely(ctx.assistantMsgId(), ctx.collectedThoughtSteps(), ctx.collectedCitations());
            if (subCtx.memoryEnabled()) {
                memoryService.extractAndSaveMemoryAsync(
                        ctx.tenantId(), ctx.actorId(), subCtx.effectiveAgentCode(),
                        ctx.sessionId(), ctx.req().message()
                );
            }
            runCoordinator.publishEvent(ctx.runId(), AgentSseEventType.DONE.eventName(), Map.of(
                    "finishReason", "stop",
                    "totalDurationMs", durationMs,
                    "promptTokens", promptTk,
                    "completionTokens", completionTk,
                    "cachedTokens", cachedTk,
                    "sessionPromptTokens", sessionUsage.getOrDefault("promptTokens", 0L),
                    "sessionCompletionTokens", sessionUsage.getOrDefault("completionTokens", 0L),
                    "sessionCachedTokens", sessionUsage.getOrDefault("cachedTokens", 0L)
            ));
        } else if (status == AgentRunStatus.CANCELLED) {
            ctx.emitThoughtStep().accept(Map.of(
                    "stepId", "llm-generate",
                    "type", ThoughtStepType.LLM.name(),
                    "title", "已中止生成",
                    "status", TraceStatus.CANCELLED.name()
            ));
            persistRichMetadataSafely(ctx.assistantMsgId(), ctx.collectedThoughtSteps(), ctx.collectedCitations());
            runCoordinator.publishEvent(ctx.runId(), AgentSseEventType.CANCELLED.eventName(), Map.of(
                    "reason", "user_cancelled",
                    "totalDurationMs", durationMs,
                    "promptTokens", promptTk,
                    "completionTokens", completionTk
            ));
        } else {
            ctx.emitThoughtStep().accept(Map.of(
                    "stepId", "llm-generate",
                    "type", ThoughtStepType.LLM.name(),
                    "title", "回复生成异常: " + errorMessage,
                    "status", TraceStatus.ERROR.name()
            ));
            persistRichMetadataSafely(ctx.assistantMsgId(), ctx.collectedThoughtSteps(), ctx.collectedCitations());
            runCoordinator.publishEvent(ctx.runId(), AgentSseEventType.ERROR.eventName(), Map.of(
                    "code", 500,
                    "message", errorMessage != null ? errorMessage : "回复生成异常",
                    "recoverable", true
            ));
        }
        runCoordinator.completeRun(ctx.runId(), status, errorMessage);

        // 5. 写入 LLM_CALL / FINAL_RESPONSE 层级化 Span 并收敛 Run 汇总指标
        OffsetDateTime endedAt = OffsetDateTime.now();
        TraceStatus traceStatus = switch (status) {
            case DONE -> TraceStatus.SUCCESS;
            case CANCELLED -> TraceStatus.CANCELLED;
            default -> TraceStatus.ERROR;
        };
        Long ttftMs = chunkAcc.firstTokenLatencyMs()[0] >= 0 ? chunkAcc.firstTokenLatencyMs()[0] : null;
        long llmDurationMs = Math.max(0L, endedAt.toInstant().toEpochMilli()
                - subCtx.llmStartedAt().toInstant().toEpochMilli());
        Map<String, Object> llmInput = new LinkedHashMap<>();
        llmInput.put("systemPrompt", subCtx.systemPrompt() != null ? subCtx.systemPrompt() : "");
        llmInput.put("userPrompt", subCtx.userPrompt() != null ? subCtx.userPrompt() : "");
        Map<String, Object> llmOutput = new LinkedHashMap<>();
        llmOutput.put("answer", subCtx.fullText().toString());
        if (!subCtx.fullThinking().isEmpty()) {
            llmOutput.put("thinking", subCtx.fullThinking().toString());
        }
        traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                subCtx.llmSpanId(), null, ctx.runId(), ctx.traceId(), ctx.tenantId(), ctx.auditUser().activeOrgUuid(),
                TraceSpanType.LLM_CALL,
                "模型推理: " + subCtx.cfg().displayName(),
                traceStatus,
                subCtx.llmStartedAt(), endedAt, llmDurationMs, ttftMs,
                subCtx.cfg().modelName(), subCtx.auditPromptVersion(),
                promptTk, completionTk, cachedTk, estCost,
                null, false, null,
                status == AgentRunStatus.ERROR ? "LLM_ERROR" : null, errorMessage,
                llmInput, llmOutput,
                Map.of("providerType", String.valueOf(subCtx.cfg().providerType()),
                        "displayName", subCtx.cfg().displayName())
        ));
        traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                null, null, ctx.runId(), ctx.traceId(), ctx.tenantId(), ctx.auditUser().activeOrgUuid(),
                TraceSpanType.FINAL_RESPONSE,
                "最终响应交付",
                traceStatus,
                endedAt, endedAt, 0L, ttftMs,
                subCtx.cfg().modelName(), subCtx.auditPromptVersion(),
                0L, 0L, 0L, BigDecimal.ZERO,
                null, false, null,
                status == AgentRunStatus.ERROR ? "RUN_ERROR" : null, errorMessage,
                Map.of("citationCount", ctx.collectedCitations().size()),
                Map.of("content", subCtx.fullText().toString()),
                null
        ));
        traceRecorder.finishRun(new AgentTraceRecorder.FinishRunCommand(
                ctx.runId(),
                subCtx.effectiveAgentCode(),
                subCtx.agentVersion(),
                subCtx.auditPromptVersion(),
                subCtx.cfg().modelName(),
                String.valueOf(subCtx.cfg().providerType()),
                traceStatus,
                errorMessage,
                subCtx.fullText().toString(),
                ttftMs,
                durationMs,
                promptTk,
                completionTk,
                cachedTk,
                estCost,
                endedAt
        ));
    }

    /**
     * 处理单个模型流式分片：累计 Token 统计、提取原生思考字段并推送给流式分离器。
     *
     * @param response 模型流式响应分片
     * @param subCtx   流式订阅上下文
     * @param acc      流式分片与用量聚合器
     */
    private void handleStreamChunk(ChatResponse response, StreamSubscribeContext subCtx, StreamChunkAccumulator acc) {
        if (response == null) {
            return;
        }
        if (response.getMetadata() != null && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            long p = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0L;
            long c = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0L;
            long cached = LlmExecutionSupport.extractCachedTokens(usage);
            if ((p > 0 || c > 0 || cached > 0)
                    && (p != acc.lastChunkUsageSig()[0] || c != acc.lastChunkUsageSig()[1] || cached != acc.lastChunkUsageSig()[2])) {
                acc.turnPromptTokens()[0] += p;
                acc.turnCompletionTokens()[0] += c;
                acc.turnCachedTokens()[0] += cached;
                acc.lastChunkUsageSig()[0] = p;
                acc.lastChunkUsageSig()[1] = c;
                acc.lastChunkUsageSig()[2] = cached;
            }
        }
        if (response.getResult() == null) {
            return;
        }
        AssistantMessage output = response.getResult().getOutput();
        if (output == null) {
            return;
        }
        String nativeThinking = contextBuilder.extractNativeThinking(output);
        if (nativeThinking != null && !nativeThinking.isEmpty()) {
            if (!acc.thinkingStarted()[0]) {
                acc.thinkingStarted()[0] = true;
                subCtx.runCtx().emitThoughtStep().accept(Map.of(
                        "stepId", "llm-generate",
                        "type", ThoughtStepType.LLM.name(),
                        "title", "模型正在深度思考...",
                        "status", TraceStatus.RUNNING.name()
                ));
            }
            subCtx.fullThinking().append(nativeThinking);
            runCoordinator.publishEvent(
                    subCtx.runCtx().runId(), AgentSseEventType.THINKING.eventName(), Map.of("delta", nativeThinking));
        }
        String textChunk = output.getText();
        if (textChunk != null && !textChunk.isEmpty()) {
            acc.parser().accept(textChunk);
        }
    }

    /**
     * 流式分片与 Token 用量聚合器。
     */
    private static final class StreamChunkAccumulator {
        private final ThinkingStreamParser parser;
        private final long[] turnPromptTokens;
        private final long[] turnCompletionTokens;
        private final long[] turnCachedTokens;
        private final long[] lastChunkUsageSig;
        private final long[] firstTokenLatencyMs;
        private final boolean[] thinkingStarted;

        /**
         * 构造流式分片与 Token 用量聚合器。
         *
         * @param parser               思考/正文分片解析器
         * @param turnPromptTokens     本轮输入 Token 累加槽
         * @param turnCompletionTokens 本轮输出 Token 累加槽
         * @param turnCachedTokens     本轮缓存命中 Token 累加槽
         * @param lastChunkUsageSig    上一分片用量签名（用于去重）
         * @param firstTokenLatencyMs  首 Token 延迟记录槽（毫秒）
         * @param thinkingStarted      是否已进入深度思考阶段标记槽
         */
        private StreamChunkAccumulator(
                ThinkingStreamParser parser,
                long[] turnPromptTokens,
                long[] turnCompletionTokens,
                long[] turnCachedTokens,
                long[] lastChunkUsageSig,
                long[] firstTokenLatencyMs,
                boolean[] thinkingStarted) {
            this.parser = parser;
            this.turnPromptTokens = turnPromptTokens;
            this.turnCompletionTokens = turnCompletionTokens;
            this.turnCachedTokens = turnCachedTokens;
            this.lastChunkUsageSig = lastChunkUsageSig;
            this.firstTokenLatencyMs = firstTokenLatencyMs;
            this.thinkingStarted = thinkingStarted;
        }

        /**
         * 获取思考与正文流式解析器。
         *
         * @return 流式解析器实例
         */
        private ThinkingStreamParser parser() {
            return parser;
        }

        /**
         * 获取本轮输入 Token 累加槽。
         *
         * @return 长度为 1 的长整型数组
         */
        private long[] turnPromptTokens() {
            return turnPromptTokens;
        }

        /**
         * 获取本轮输出 Token 累加槽。
         *
         * @return 长度为 1 的长整型数组
         */
        private long[] turnCompletionTokens() {
            return turnCompletionTokens;
        }

        /**
         * 获取本轮缓存命中 Token 累加槽。
         *
         * @return 长度为 1 的长整型数组
         */
        private long[] turnCachedTokens() {
            return turnCachedTokens;
        }

        /**
         * 获取上一分片用量签名数组（用于识别重复推送的累计用量）。
         *
         * @return 长度为 3 的长整型数组
         */
        private long[] lastChunkUsageSig() {
            return lastChunkUsageSig;
        }

        /**
         * 获取首 Token 延迟记录槽（毫秒）。
         *
         * @return 长度为 1 的长整型数组
         */
        private long[] firstTokenLatencyMs() {
            return firstTokenLatencyMs;
        }

        /**
         * 获取深度思考阶段启动标记槽。
         *
         * @return 长度为 1 的布尔数组
         */
        private boolean[] thinkingStarted() {
            return thinkingStarted;
        }
    }
}
