package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.api.admin.enums.AiUsageScene;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditRiskAssessment;
import com.cudx.cloud.common.audit.AuditRiskAssessor;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.enums.AgentSseEventType;
import com.cudx.cloud.runtime.enums.ChatMessageRole;
import com.cudx.cloud.runtime.enums.ChatMessageStatus;
import com.cudx.cloud.runtime.enums.ThoughtStepType;
import com.cudx.cloud.runtime.enums.TraceSourceScene;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.execution.AgentRunCoordinator;
import com.cudx.cloud.runtime.model.DynamicChatModelFactory;
import com.cudx.cloud.runtime.model.LlmExecutionSupport;
import com.cudx.cloud.runtime.model.ThinkingStreamParser;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import com.cudx.cloud.runtime.security.TokenQuotaGuard;
import com.cudx.cloud.runtime.service.AgentChatService;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.tool.AgentRetrievalTools;
import com.cudx.cloud.runtime.tool.BusinessIntegrationToolFactory;
import com.cudx.cloud.runtime.tool.NacosSkillTools;
import com.cudx.cloud.runtime.tool.RetrievalToolClient;
import com.cudx.cloud.runtime.trace.AgentTraceRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Agent SSE 流式对话编排与运行任务控制服务实现。
 */
@Slf4j
@Service
public class AgentChatServiceImpl implements AgentChatService {

    private static final long SSE_TIMEOUT_MS = 600_000L;
    private static final Duration STREAM_CHUNK_IDLE_TIMEOUT = Duration.ofSeconds(120);
    private static final String DEFAULT_AGENT_CODE = "cudx-agent";

    private final DynamicChatModelFactory modelFactory;
    private final SessionService sessionService;
    private final MemoryService memoryService;
    private final AgentAppInternalClient agentAppInternalClient;
    private final RetrievalToolClient retrievalToolClient;
    private final BusinessIntegrationToolFactory businessIntegrationToolFactory;
    private final NacosAiRegistryClient nacosAiRegistryClient;
    private final RoleSkillAuthClient roleSkillAuthClient;
    private final AuditReporter auditReporter;
    private final ObjectMapper objectMapper;
    private final AgentChatContextBuilder contextBuilder;
    private final TokenQuotaGuard tokenQuotaGuard;
    private final AgentRunCoordinator runCoordinator;
    private final AgentTraceRecorder traceRecorder;

    /**
     * 兼容构造方法（默认使用本地运行态协同器，便于单元测试直接实例化）。
     */
    public AgentChatServiceImpl(
            DynamicChatModelFactory modelFactory,
            SessionService sessionService,
            MemoryService memoryService,
            AgentAppInternalClient agentAppInternalClient,
            RetrievalToolClient retrievalToolClient,
            BusinessIntegrationToolFactory businessIntegrationToolFactory,
            NacosAiRegistryClient nacosAiRegistryClient,
            RoleSkillAuthClient roleSkillAuthClient,
            AuditReporter auditReporter,
            ObjectMapper objectMapper,
            AgentChatContextBuilder contextBuilder,
            TokenQuotaGuard tokenQuotaGuard
    ) {
        this(
                modelFactory, sessionService, memoryService, agentAppInternalClient,
                retrievalToolClient, businessIntegrationToolFactory, nacosAiRegistryClient,
                roleSkillAuthClient, auditReporter, objectMapper, contextBuilder, tokenQuotaGuard,
                AgentRunCoordinator.localOnly(objectMapper), null
        );
    }

    /**
     * 兼容十三参构造方法（便于既有单元测试直接实例化）。
     */
    public AgentChatServiceImpl(
            DynamicChatModelFactory modelFactory,
            SessionService sessionService,
            MemoryService memoryService,
            AgentAppInternalClient agentAppInternalClient,
            RetrievalToolClient retrievalToolClient,
            BusinessIntegrationToolFactory businessIntegrationToolFactory,
            NacosAiRegistryClient nacosAiRegistryClient,
            RoleSkillAuthClient roleSkillAuthClient,
            AuditReporter auditReporter,
            ObjectMapper objectMapper,
            AgentChatContextBuilder contextBuilder,
            TokenQuotaGuard tokenQuotaGuard,
            AgentRunCoordinator runCoordinator
    ) {
        this(
                modelFactory, sessionService, memoryService, agentAppInternalClient,
                retrievalToolClient, businessIntegrationToolFactory, nacosAiRegistryClient,
                roleSkillAuthClient, auditReporter, objectMapper, contextBuilder, tokenQuotaGuard,
                runCoordinator, null
        );
    }

    /**
     * Spring 自动装配完整构造方法，注入分布式运行态协同器与全链路 Trace 采集器。
     */
    @Autowired
    public AgentChatServiceImpl(
            DynamicChatModelFactory modelFactory,
            SessionService sessionService,
            MemoryService memoryService,
            AgentAppInternalClient agentAppInternalClient,
            RetrievalToolClient retrievalToolClient,
            BusinessIntegrationToolFactory businessIntegrationToolFactory,
            NacosAiRegistryClient nacosAiRegistryClient,
            RoleSkillAuthClient roleSkillAuthClient,
            AuditReporter auditReporter,
            ObjectMapper objectMapper,
            AgentChatContextBuilder contextBuilder,
            TokenQuotaGuard tokenQuotaGuard,
            AgentRunCoordinator runCoordinator,
            ObjectProvider<AgentTraceRecorder> traceRecorderProvider
    ) {
        this.modelFactory = modelFactory;
        this.sessionService = sessionService;
        this.memoryService = memoryService;
        this.agentAppInternalClient = agentAppInternalClient;
        this.retrievalToolClient = retrievalToolClient;
        this.businessIntegrationToolFactory = businessIntegrationToolFactory;
        this.nacosAiRegistryClient = nacosAiRegistryClient;
        this.roleSkillAuthClient = roleSkillAuthClient;
        this.auditReporter = auditReporter;
        this.objectMapper = objectMapper;
        this.contextBuilder = contextBuilder;
        this.tokenQuotaGuard = tokenQuotaGuard;
        this.runCoordinator = runCoordinator != null ? runCoordinator : AgentRunCoordinator.localOnly(objectMapper);
        this.traceRecorder = traceRecorderProvider != null && traceRecorderProvider.getIfAvailable() != null
                ? traceRecorderProvider.getIfAvailable()
                : AgentTraceRecorder.noop(objectMapper);
    }

    /**
     * 主动中止指定 runId 对应的流式生成任务（支持本机即时中止与多副本 Redis 跨节点广播，强校验归属权）。
     *
     * @param runId 流式运行 ID
     */
    @Override
    public void cancelRun(String runId) {
        runCoordinator.requestCancel(runId, UserContextHolder.get());
    }

    /**
     * 断线重连续传 SSE 对话流（自动补发 {@code lastEventId} 之后遗漏的事件并续接实时流）。
     *
     * @param runId       流式运行 ID
     * @param lastEventId 客户端已接收的最后事件序号
     * @return 续传 SSE 发射器
     */
    @Override
    public SseEmitter reconnectRun(String runId, long lastEventId) {
        return runCoordinator.reconnectStream(runId, lastEventId, UserContextHolder.get());
    }

    /**
     * 发起 SSE 流式对话，使用虚拟线程异步驱动模型调用并透传用户上下文。
     *
     * @param req 流式对话请求参数
     * @return SSE 事件发射器
     */
    @Override
    public SseEmitter streamChat(ChatStreamRequest req) {
        final UserContext auditUser = UserContextHolder.get();
        if (auditUser == null || !auditUser.isAuthenticated() || auditUser.tenantId() == null || auditUser.tenantId().isBlank()) {
            // 未登录或缺少租户上下文
            throw BusinessException.of(RuntimeErrorCode.TENANT_CONTEXT_MISSING);
        }
        tokenQuotaGuard.assertChatQuotaAvailable(auditUser);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        String runId = UuidV7Util.nextIdString();
        Instant receivedAt = Instant.now();
        String auditTraceId = AuditReporter.resolveCurrentTraceId();
        String auditActorId = auditUser.userId();
        String auditActorName = auditUser.username() != null ? auditUser.username() : auditUser.userId();
        String auditTenantId = auditUser.tenantId().trim();
        String userRoles = auditUser.roles() != null ? String.join(",", auditUser.roles()) : "";

        // 首次发送消息时自动创建会话；已有会话必须先校验归属防水平越权，并获取会话互斥锁防并发串轮
        UUID sessionId = resolveOrCreateSession(req);
        runCoordinator.acquireSessionLock(auditTenantId, sessionId, runId);

        UUID userMsgId;
        UUID assistantMsgId;
        try {
            userMsgId = sessionService.saveMessage(
                    sessionId, ChatMessageRole.USER.name(), req.message(), ChatMessageStatus.DONE.name());
            assistantMsgId = sessionService.saveMessage(
                    sessionId, ChatMessageRole.ASSISTANT.name(), "", ChatMessageStatus.STREAMING.name());
        } catch (RuntimeException ex) {
            runCoordinator.releaseSessionLock(auditTenantId, sessionId, runId);
            throw ex;
        }
        runCoordinator.startRun(new AgentRunCoordinator.StartRunCommand(
                runId, auditTenantId, auditActorId, sessionId, userMsgId, assistantMsgId, emitter));

        // 评估本轮用户输入风险等级并上报 Agent 用户输入轨迹与可观测 Run
        AuditRiskAssessment promptRisk = AuditRiskAssessor.assessPrompt(req.message());
        OffsetDateTime startedOffset = receivedAt.atOffset(ZoneOffset.UTC);
        traceRecorder.startRun(new AgentTraceRecorder.StartRunCommand(
                runId, auditTraceId, auditTenantId, auditUser.activeOrgUuid(),
                auditActorId, auditActorName, sessionId.toString(),
                TraceSourceScene.CHAT, req.agentAppId(), DEFAULT_AGENT_CODE, null,
                req.promptKey(), null, null, req.message(),
                Map.of("webSearch", Boolean.TRUE.equals(req.enableWebSearch())),
                startedOffset
        ));
        if (promptRisk.level() != AuditRiskLevel.LOW) {
            traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    null, null, runId, auditTraceId, auditTenantId, auditUser.activeOrgUuid(),
                    TraceSpanType.GUARDRAIL,
                    "输入风险检测: " + promptRisk.level().name(),
                    TraceStatus.SUCCESS,
                    startedOffset, OffsetDateTime.now(), 0L, null,
                    null, req.promptKey(), 0L, 0L, 0L, BigDecimal.ZERO,
                    null, false, null, null, null,
                    Map.of("message", req.message() != null ? req.message() : ""),
                    Map.of("riskLevel", promptRisk.level().name(),
                            "guardrailType", promptRisk.guardrailType() != null ? promptRisk.guardrailType() : "",
                            "detail", promptRisk.detail() != null ? promptRisk.detail() : ""),
                    null
            ));
        }
        auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                auditTenantId, sessionId.toString(), runId, "user-input", AgentAuditEventType.USER_INPUT.name(),
                auditTraceId, auditActorId, auditActorName, DEFAULT_AGENT_CODE,
                null, null, null, null,
                null, null, null, promptRisk.level(),
                null, req.promptKey(), null,
                0, 0, 0, BigDecimal.ZERO, 0L, AuditStatus.SUCCESS, null,
                null, null, null, null,
                promptRisk.guardrailType(), false, promptRisk.detail(),
                req.message(), null
        ));

        Map<String, Map<String, Object>> collectedThoughtSteps = Collections.synchronizedMap(new LinkedHashMap<>());
        List<Object> collectedCitations = Collections.synchronizedList(new ArrayList<>());
        Consumer<Map<String, Object>> emitThoughtStep = step -> {
            if (step != null && step.get("stepId") != null) {
                collectedThoughtSteps.put(String.valueOf(step.get("stepId")), step);
            }
            runCoordinator.publishEvent(runId, AgentSseEventType.THOUGHT_STEP.eventName(), step);
        };
        Consumer<CitationItem> emitCitation = citation -> {
            if (citation != null) {
                synchronized (collectedCitations) {
                    boolean duplicated = collectedCitations.stream().anyMatch(existing ->
                            existing instanceof CitationItem item
                                    && Objects.equals(item.id(), citation.id())
                                    && Objects.equals(item.urlOrFileName(), citation.urlOrFileName()));
                    if (!duplicated) {
                        collectedCitations.add(citation);
                    }
                }
            }
            runCoordinator.publishEvent(runId, AgentSseEventType.CITATION.eventName(), citation);
        };

        // 立即发送服务端签收回执（ack），在调用下游模型前即向前端证明消息已送达并开始处理
        log.info("收到流式对话请求: runId={}, sessionId={}, agentAppId={}, modelId={}, webSearch={}",
                runId, sessionId, req.agentAppId(), req.modelId(), Boolean.TRUE.equals(req.enableWebSearch()));
        sendInitialAckEvents(new InitialAckSpec(
                emitter, runId, sessionId, userMsgId, assistantMsgId, receivedAt, emitThoughtStep));

        ChatRunContext runCtx = new ChatRunContext(
                req, auditUser, auditTenantId, auditActorId, auditActorName, auditTraceId, userRoles,
                runId, sessionId, userMsgId, assistantMsgId, receivedAt, promptRisk,
                emitter, collectedThoughtSteps, collectedCitations, emitThoughtStep, emitCitation
        );

        Thread.startVirtualThread(UserContextHolder.wrap(() -> executeChatRun(runCtx)));
        return emitter;
    }

    /**
     * 单次流式对话运行上下文聚合对象。
     */
    private record ChatRunContext(
            ChatStreamRequest req,
            UserContext auditUser,
            String tenantId,
            String actorId,
            String actorName,
            String traceId,
            String userRoles,
            String runId,
            UUID sessionId,
            UUID userMsgId,
            UUID assistantMsgId,
            Instant receivedAt,
            AuditRiskAssessment promptRisk,
            SseEmitter emitter,
            Map<String, Map<String, Object>> collectedThoughtSteps,
            List<Object> collectedCitations,
            Consumer<Map<String, Object>> emitThoughtStep,
            Consumer<CitationItem> emitCitation
    ) {}

    /**
     * 解析后的 Prompt 与模型参数快照。
     */
    private record ResolvedPromptConfig(
            String customPrompt,
            String userPromptTemplate,
            Map<String, Object> modelParams,
            String promptVersion,
            Map<String, Object> mergedVars
    ) {}

    /**
     * 已装配工具与降级前置检索上下文。
     */
    private record PreparedToolBundle(
            List<Object> activeTools,
            BusinessIntegrationToolFactory.ToolBuildResult businessTools,
            List<NacosAiRegistryClient.SkillSummary> authorizedSkills,
            String loadedSkillInstructions,
            String preRetrievedContext
    ) {}

    /**
     * 在虚拟线程中执行单次流式对话的完整编排流程。
     *
     * @param ctx 本轮对话运行上下文
     */
    private void executeChatRun(ChatRunContext ctx) {
        StringBuilder fullText = new StringBuilder();
        StringBuilder fullThinking = new StringBuilder();
        AtomicBoolean finalized = new AtomicBoolean(false);
        // 准备阶段取消处理器：通过 CAS 保证全链路仅执行一次终态落库，并在进入流订阅前也能即时响应中止
        Runnable earlyCancelHandler = () -> {
            if (!finalized.compareAndSet(false, true)) {
                return;
            }
            // 在独立虚拟线程异步落库与广播 CANCELLED 事件，避免阻塞取消调用方线程
            Thread.startVirtualThread(UserContextHolder.wrap(() -> {
                sessionService.updateMessage(
                        ctx.assistantMsgId(), fullText.toString(), fullThinking.toString(), ChatMessageStatus.CANCELLED.name());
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
                        TraceStatus.CANCELLED, "用户主动中止", fullText.toString(),
                        null, elapsed, 0L, 0L, 0L, BigDecimal.ZERO, OffsetDateTime.now()));
            }));
        };
        runCoordinator.bindWorkerThread(ctx.runId(), Thread.currentThread(), earlyCancelHandler);

        try {
            if (runCoordinator.isCancelled(ctx.runId()) || Thread.currentThread().isInterrupted()) {
                earlyCancelHandler.run();
                return;
            }
            // 1. 加载 Agent 应用配置与模型运行期配置
            AgentAppRuntimeConfig appConfig = loadAgentAppConfig(ctx);
            String effectiveAgentCode = appConfig != null ? appConfig.appCode() : DEFAULT_AGENT_CODE;
            boolean memoryEnabled = appConfig == null || appConfig.memoryEnabled();
            UUID effectiveModelId = ctx.req().modelId() != null
                    ? ctx.req().modelId()
                    : (appConfig != null ? appConfig.modelDefinitionId() : null);

            ModelRuntimeConfig cfg = modelFactory.fetchRuntimeConfig(effectiveModelId, ctx.tenantId());
            runCoordinator.publishEvent(ctx.runId(), AgentSseEventType.META.eventName(), Map.of(
                    "runId", ctx.runId(),
                    "sessionId", ctx.sessionId().toString(),
                    "messageId", ctx.assistantMsgId().toString(),
                    "modelName", cfg.displayName()
            ));
            ctx.emitThoughtStep().accept(Map.of(
                    "stepId", "model-route",
                    "type", ThoughtStepType.MODEL.name(),
                    "title", "已路由至模型: " + cfg.displayName() + " (" + cfg.providerType() + ")",
                    "status", TraceStatus.SUCCESS.name()
            ));
            ctx.emitThoughtStep().accept(Map.of(
                    "stepId", "llm-generate",
                    "type", ThoughtStepType.LLM.name(),
                    "title", "模型正在思考并生成回复...",
                    "status", TraceStatus.RUNNING.name()
            ));

            // 2. 召回长期语义记忆与会话摘要
            OffsetDateTime memStart = OffsetDateTime.now();
            String memoryContext = memoryEnabled
                    ? contextBuilder.recallMemoryContext(
                            new AgentChatContextBuilder.MemoryRecallRequest(
                                    ctx.tenantId(), ctx.actorId(), effectiveAgentCode, ctx.sessionId(), ctx.req().message()
                            ),
                            ctx.emitThoughtStep()
                    )
                    : "";
            if (memoryEnabled) {
                OffsetDateTime memEnd = OffsetDateTime.now();
                long memDuration = Math.max(0L, memEnd.toInstant().toEpochMilli() - memStart.toInstant().toEpochMilli());
                traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                        null, null, ctx.runId(), ctx.traceId(), ctx.tenantId(), ctx.auditUser().activeOrgUuid(),
                        TraceSpanType.MEMORY_RECALL,
                        "长期记忆与摘要召回",
                        TraceStatus.SUCCESS,
                        memStart, memEnd, memDuration, null,
                        null, null, 0L, 0L, 0L, BigDecimal.ZERO,
                        null, false, null, null, null,
                        Map.of("query", ctx.req().message() != null ? ctx.req().message() : ""),
                        Map.of("recalled", memoryContext != null && !memoryContext.isBlank(),
                                "contextLength", memoryContext != null ? memoryContext.length() : 0,
                                "context", memoryContext != null ? memoryContext : ""),
                        null
                ));
            }

            // 3. 解析 Prompt 工坊模板与推理参数
            ResolvedPromptConfig promptCfg = resolvePromptConfig(ctx, appConfig, memoryContext);

            // 4. 装配技能白名单、业务接口工具与检索工具
            PreparedToolBundle tools = prepareTools(new ToolPrepareContext(
                    ctx, appConfig, cfg, effectiveAgentCode, promptCfg.promptVersion()));

            if (runCoordinator.isCancelled(ctx.runId()) || Thread.currentThread().isInterrupted()) {
                earlyCancelHandler.run();
                return;
            }

            // 5. 构造系统/用户提示词与多轮历史消息，发起流式订阅
            ChatModel chatModel = modelFactory.createChatModel(cfg, promptCfg.modelParams());
            ChatClient chatClient = ChatClient.builder(chatModel).build();
            boolean hasAnyNativeTool = !tools.activeTools().isEmpty() || !tools.businessTools().callbacks().isEmpty();
            String systemPrompt = contextBuilder.buildSystemPrompt(new AgentChatContextBuilder.SystemPromptContext(
                    hasAnyNativeTool,
                    !tools.preRetrievedContext().isEmpty(),
                    tools.authorizedSkills(),
                    tools.businessTools().endpoints(),
                    promptCfg.customPrompt(),
                    tools.loadedSkillInstructions()
            ));
            String effectiveUserInput = !promptCfg.userPromptTemplate().isBlank()
                    ? LlmExecutionSupport.applyTemplateVariables(promptCfg.userPromptTemplate(), promptCfg.mergedVars())
                    : ctx.req().message();
            String userPrompt = tools.preRetrievedContext().isEmpty()
                    ? effectiveUserInput
                    : "请结合以下检索到的参考资料回答用户问题，并在回答中标注依据来源：\n\n"
                    + tools.preRetrievedContext()
                    + "\n用户问题：" + effectiveUserInput;

            List<Message> historyMessages = (appConfig != null
                    && (appConfig.contextMaxMessages() != null || appConfig.contextMaxChars() != null))
                    ? contextBuilder.loadHistoryMessages(
                            ctx.sessionId(), ctx.userMsgId(),
                            appConfig.contextMaxMessages(), appConfig.contextMaxChars())
                    : contextBuilder.loadHistoryMessages(ctx.sessionId(), ctx.userMsgId());
            ChatClient.ChatClientRequestSpec promptSpec = chatClient.prompt().system(systemPrompt);
            if (!historyMessages.isEmpty()) {
                promptSpec = promptSpec.messages(historyMessages);
            }
            promptSpec = promptSpec.user(userPrompt);
            if (!tools.activeTools().isEmpty()) {
                promptSpec = promptSpec.tools(tools.activeTools().toArray());
            }
            if (!tools.businessTools().callbacks().isEmpty()) {
                promptSpec = promptSpec.toolCallbacks(tools.businessTools().callbacks());
            }

            String agentVerLabel = appConfig != null && appConfig.versionNo() > 0 ? "v" + appConfig.versionNo() : null;
            String llmSpanId = traceRecorder.beginLlmCall(ctx.runId());
            StreamSubscribeContext subCtx = new StreamSubscribeContext(
                    ctx, cfg, effectiveAgentCode, agentVerLabel, memoryEnabled, promptCfg.promptVersion(),
                    systemPrompt, userPrompt, llmSpanId, OffsetDateTime.now(),
                    fullText, fullThinking, finalized
            );
            subscribeChatStream(promptSpec, subCtx);
        } catch (Exception ex) {
            if (runCoordinator.isCancelled(ctx.runId()) || Thread.currentThread().isInterrupted()) {
                earlyCancelHandler.run();
                return;
            }
            if (!finalized.compareAndSet(false, true)) {
                return;
            }
            String errMsg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            sessionService.updateMessage(
                    ctx.assistantMsgId(), fullText.toString(), fullThinking.toString(), ChatMessageStatus.ERROR.name());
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
                    TraceStatus.ERROR, errMsg, fullText.toString(),
                    null, elapsed, 0L, 0L, 0L, BigDecimal.ZERO, OffsetDateTime.now()));
        }
    }

    /**
     * 流式订阅阶段状态上下文。
     */
    private record StreamSubscribeContext(
            ChatRunContext runCtx,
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
     * 订阅模型流式响应，配置分片空闲超时，并将终态落库统一收敛至虚拟线程（绝不阻塞 Netty I/O 线程）。
     *
     * @param promptSpec Spring AI 请求规格
     * @param subCtx     流式订阅上下文
     */
    private void subscribeChatStream(ChatClient.ChatClientRequestSpec promptSpec, StreamSubscribeContext subCtx) {
        ChatRunContext ctx = subCtx.runCtx();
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
        ChatRunContext ctx = subCtx.runCtx();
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
        ChatRunContext ctx = subCtx.runCtx();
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

    private record InitialAckSpec(
            SseEmitter emitter,
            String runId,
            UUID sessionId,
            UUID userMsgId,
            UUID assistantMsgId,
            Instant receivedAt,
            Consumer<Map<String, Object>> emitThoughtStep
    ) {}

    private record ToolPrepareContext(
            ChatRunContext runCtx,
            AgentAppRuntimeConfig appConfig,
            ModelRuntimeConfig cfg,
            String effectiveAgentCode,
            String auditPromptVersion
    ) {}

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
     * 校验或创建对话会话。
     *
     * @param req 流式对话请求
     * @return 会话 ID
     */
    private UUID resolveOrCreateSession(ChatStreamRequest req) {
        if (req.sessionId() != null) {
            sessionService.assertSessionOwned(req.sessionId());
            if (req.modelId() != null) {
                sessionService.updateSessionModel(req.sessionId(), req.modelId());
            }
            if (req.agentAppId() != null) {
                sessionService.updateSessionAgentApp(req.sessionId(), req.agentAppId());
            }
            return req.sessionId();
        }
        return sessionService.createSession(
                contextBuilder.truncateTitle(req.message()), req.modelId(), req.agentAppId());
    }

    /**
     * 发送初始签收回执与路由中思考节点事件。
     *
     * @param spec 初始签收回执参数规格
     */
    private void sendInitialAckEvents(InitialAckSpec spec) {
        runCoordinator.publishEvent(spec.runId(), AgentSseEventType.ACK.eventName(), Map.of(
                "runId", spec.runId(),
                "sessionId", spec.sessionId().toString(),
                "userMessageId", spec.userMsgId().toString(),
                "assistantMessageId", spec.assistantMsgId().toString(),
                "receivedAt", spec.receivedAt().toString(),
                "status", "RECEIVED",
                "message", "服务端已收到消息，正在处理中..."
        ));
        spec.emitThoughtStep().accept(Map.of(
                "stepId", "server-ack",
                "type", ThoughtStepType.SYSTEM.name(),
                "title", "服务端已签收消息，开始调度处理",
                "status", TraceStatus.SUCCESS.name()
        ));
        spec.emitThoughtStep().accept(Map.of(
                "stepId", "model-route",
                "type", ThoughtStepType.MODEL.name(),
                "title", "正在解析模型配置与路由...",
                "status", TraceStatus.RUNNING.name()
        ));
    }

    /**
     * 加载可选的 Agent 应用运行期配置快照。
     *
     * @param ctx 对话运行上下文
     * @return Agent 应用配置，未指定或加载失败时返回 {@code null}
     */
    private AgentAppRuntimeConfig loadAgentAppConfig(ChatRunContext ctx) {
        UUID effectiveAppId = ctx.req().agentAppId();
        if (effectiveAppId == null && ctx.sessionId() != null) {
            effectiveAppId = sessionService.getSessionAgentAppIdInternal(ctx.sessionId());
        }
        if (effectiveAppId == null) {
            return null;
        }
        try {
            R<AgentAppRuntimeConfig> appResp = agentAppInternalClient.getRuntimeConfig(
                    effectiveAppId, ctx.tenantId(), false);
            if (appResp != null && appResp.data() != null) {
                AgentAppRuntimeConfig appConfig = appResp.data();
                ctx.emitThoughtStep().accept(Map.of(
                        "stepId", "agent-app",
                        "type", ThoughtStepType.SYSTEM.name(),
                        "title", "已加载 Agent 应用: " + appConfig.appName() + " (v" + appConfig.versionNo() + ")",
                        "status", TraceStatus.SUCCESS.name()
                ));
                return appConfig;
            }
        } catch (Exception appEx) {
            log.warn("加载 Agent 应用配置失败，将回退默认助手模式: appId={}, reason={}",
                    effectiveAppId, appEx.getMessage());
        }
        return null;
    }

    /**
     * 解析 Prompt 工坊模板、变量替换、记忆拼接与推荐推理参数。
     *
     * @param ctx           对话运行上下文
     * @param appConfig     Agent 应用配置
     * @param memoryContext 召回的记忆上下文
     * @return 解析后的 Prompt 与模型参数配置
     */
    private ResolvedPromptConfig resolvePromptConfig(
            ChatRunContext ctx,
            AgentAppRuntimeConfig appConfig,
            String memoryContext
    ) {
        ChatStreamRequest req = ctx.req();
        String customPrompt = (appConfig != null && appConfig.systemPrompt() != null && !appConfig.systemPrompt().isBlank())
                ? appConfig.systemPrompt()
                : null;
        String userPromptTemplate = (appConfig != null && appConfig.userPromptTemplate() != null)
                ? appConfig.userPromptTemplate() : "";
        Map<String, Object> effectiveModelParams = (appConfig != null && appConfig.modelParams() != null)
                ? appConfig.modelParams() : Map.of();
        String effectivePromptVersion = appConfig != null
                ? LlmExecutionSupport.formatPromptVersion(appConfig.promptCode(), appConfig.promptVersionNo())
                : req.promptKey();

        Map<String, Object> mergedVars = new LinkedHashMap<>();
        if (req.promptVariables() != null) {
            mergedVars.putAll(req.promptVariables());
        }
        mergedVars.putIfAbsent("input", req.message() != null ? req.message() : "");

        if (req.promptKey() != null && !req.promptKey().isBlank()) {
            PromptRenderResult rendered = contextBuilder.resolvePromptFromWorkshop(
                    req.promptKey(), ctx.tenantId(), mergedVars);
            if (rendered != null) {
                customPrompt = rendered.renderedSystemPrompt();
                if (!rendered.renderedUserPrompt().isBlank()) {
                    userPromptTemplate = rendered.renderedUserPrompt();
                }
                if (!rendered.modelParams().isEmpty()) {
                    effectiveModelParams = rendered.modelParams();
                }
                effectivePromptVersion = LlmExecutionSupport.formatPromptVersion(
                        rendered.templateCode(), rendered.versionNo());
                ctx.emitThoughtStep().accept(Map.of(
                        "stepId", "prompt-template",
                        "type", ThoughtStepType.SKILL.name(),
                        "title", "已加载 Prompt 模板: " + rendered.templateCode() + " (v" + rendered.versionNo() + ")",
                        "status", TraceStatus.SUCCESS.name()
                ));
            } else {
                String fallbackPrompt = nacosAiRegistryClient.getPromptTemplate(req.promptKey());
                if (fallbackPrompt != null) {
                    customPrompt = LlmExecutionSupport.applyTemplateVariables(fallbackPrompt, mergedVars);
                    effectivePromptVersion = req.promptKey();
                    ctx.emitThoughtStep().accept(Map.of(
                            "stepId", "prompt-template",
                            "type", ThoughtStepType.SKILL.name(),
                            "title", "已加载 Prompt 模板: " + req.promptKey(),
                            "status", TraceStatus.SUCCESS.name()
                    ));
                }
            }
        } else if (customPrompt != null) {
            customPrompt = LlmExecutionSupport.applyTemplateVariables(customPrompt, mergedVars);
        }
        if (memoryContext != null && !memoryContext.isEmpty()) {
            customPrompt = (customPrompt != null ? customPrompt + "\n\n" : "") + memoryContext;
        }
        return new ResolvedPromptConfig(customPrompt, userPromptTemplate, effectiveModelParams, effectivePromptVersion, mergedVars);
    }

    /**
     * 按角色权限与模型能力装配技能白名单、业务接口工具与知识库/联网检索工具。
     *
     * @param prepareCtx 工具装配上下文
     * @return 已装配的工具包与前置检索上下文
     */
    private PreparedToolBundle prepareTools(ToolPrepareContext prepareCtx) {
        ChatRunContext ctx = prepareCtx.runCtx();
        AgentAppRuntimeConfig appConfig = prepareCtx.appConfig();
        ModelRuntimeConfig cfg = prepareCtx.cfg();
        String effectiveAgentCode = prepareCtx.effectiveAgentCode();
        String auditPromptVersion = prepareCtx.auditPromptVersion();
        ChatStreamRequest req = ctx.req();
        boolean webEnabled = Boolean.TRUE.equals(req.enableWebSearch())
                || (req.enableWebSearch() == null && appConfig != null && appConfig.webSearchEnabled());
        Set<UUID> mergedKbSet = new LinkedHashSet<>();
        if (appConfig != null && appConfig.kbIds() != null) {
            mergedKbSet.addAll(appConfig.kbIds());
        }
        if (req.knowledgeBaseIds() != null) {
            mergedKbSet.addAll(req.knowledgeBaseIds());
        }
        List<UUID> kbIds = new ArrayList<>(mergedKbSet);
        List<UUID> docIds = req.attachmentDocIds() != null ? req.attachmentDocIds() : List.of();
        boolean docEnabled = !kbIds.isEmpty() || !docIds.isEmpty();

        RoleSkillAuthClient.SkillAccessScope skillScope = roleSkillAuthClient.resolveScope(ctx.userRoles());
        List<NacosAiRegistryClient.SkillSummary> authorizedSkills = skillScope.allowedSkillNames().isEmpty()
                ? List.of()
                : nacosAiRegistryClient.listOnlineSkills().stream()
                .filter(s -> skillScope.canUseSkill(s.name()))
                .toList();

        StringBuilder loadedSkillInstructions = new StringBuilder();
        if (req.mentionedSkills() != null && !req.mentionedSkills().isEmpty()) {
            for (String skillName : req.mentionedSkills()) {
                if (skillName == null || skillName.isBlank()) {
                    continue;
                }
                String trimmed = skillName.trim();
                if (!skillScope.canUseSkill(trimmed)) {
                    log.warn("拦截未授权的技能调用「{}」: roles=[{}]", trimmed, ctx.userRoles());
                    auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                            ctx.tenantId(), ctx.sessionId().toString(), ctx.runId(), "guardrail-skill-" + trimmed,
                            AgentAuditEventType.GUARDRAIL.name(),
                            ctx.traceId(), ctx.actorId(), ctx.actorName(), effectiveAgentCode,
                            null, null, null, null,
                            trimmed, Map.of("requestedSkill", trimmed, "userRoles", ctx.userRoles()),
                            null, AuditRiskLevel.HIGH,
                            cfg.displayName(), auditPromptVersion, null,
                            0, 0, 0, BigDecimal.ZERO, 0L, AuditStatus.BLOCKED, "未授权技能调用已被拦截",
                            null, null, null, null,
                            "UNAUTHORIZED_SKILL", true,
                            "角色 [" + ctx.userRoles() + "] 尝试调用未授权技能: " + trimmed,
                            req.message(), null
                    ));
                    ctx.emitThoughtStep().accept(Map.of(
                            "stepId", "skill-denied-" + trimmed,
                            "type", ThoughtStepType.SKILL.name(),
                            "title", "已拦截未授权技能: " + trimmed,
                            "status", TraceStatus.ERROR.name()
                    ));
                    traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                            null, null, ctx.runId(), ctx.traceId(), ctx.tenantId(), ctx.auditUser().activeOrgUuid(),
                            TraceSpanType.GUARDRAIL,
                            "拦截未授权技能: " + trimmed,
                            TraceStatus.BLOCKED,
                            OffsetDateTime.now(), OffsetDateTime.now(), 0L, null,
                            cfg.modelName(), auditPromptVersion, 0L, 0L, 0L, BigDecimal.ZERO,
                            trimmed, false, null, "UNAUTHORIZED_SKILL", "未授权技能调用已被拦截",
                            Map.of("requestedSkill", trimmed), Map.of("blocked", true), null
                    ));
                    continue;
                }
                try {
                    NacosAiRegistryClient.SkillDetail detail = nacosAiRegistryClient.getSkillDetail(trimmed);
                    loadedSkillInstructions.append("\n\n### 已激活技能：").append(detail.name()).append("\n")
                            .append(detail.skillMdContent());
                    ctx.emitThoughtStep().accept(Map.of(
                            "stepId", "skill-" + trimmed,
                            "type", ThoughtStepType.SKILL.name(),
                            "title", "已激活技能: " + trimmed,
                            "status", TraceStatus.SUCCESS.name()
                    ));
                } catch (Exception ex) {
                    log.warn("预加载提及的技能「{}」失败: {}", trimmed, ex.getMessage());
                }
            }
        }

        BusinessIntegrationToolFactory.ToolBuildResult businessTools = BusinessIntegrationToolFactory.ToolBuildResult.EMPTY;
        if (cfg.supportsToolCalling() && appConfig != null && !appConfig.toolCodes().isEmpty()) {
            Set<String> userRoleSet = ctx.auditUser().roles() != null ? ctx.auditUser().roles() : Set.of();
            businessTools = businessIntegrationToolFactory.buildTools(
                    new BusinessIntegrationToolFactory.ToolBuildContext(
                            ctx.tenantId(), ctx.runId(), ctx.sessionId().toString(), effectiveAgentCode,
                            ctx.actorId(), ctx.actorName(), ctx.traceId(),
                            appConfig.toolCodes(), userRoleSet, ctx.auditUser().admin(),
                            ctx.emitThoughtStep(), null
                    ));
        }

        List<Object> activeTools = new ArrayList<>();
        StringBuilder preRetrievedContext = new StringBuilder();
        if (cfg.supportsToolCalling() && !authorizedSkills.isEmpty()) {
            activeTools.add(new NacosSkillTools(
                    nacosAiRegistryClient,
                    skillScope.allowedSkillNames(),
                    ctx.emitThoughtStep()
            ));
        }
        AgentRetrievalTools.TraceHook retrievalTraceHook = new AgentRetrievalTools.TraceHook(
                traceRecorder, ctx.runId(), ctx.traceId(), ctx.tenantId(), ctx.auditUser().activeOrgUuid());
        if (webEnabled || docEnabled) {
            if (cfg.supportsToolCalling()) {
                if (docEnabled) {
                    activeTools.add(new AgentRetrievalTools.DocTools(
                            retrievalToolClient, kbIds, docIds, ctx.sessionId(),
                            ctx.emitThoughtStep(), ctx.emitCitation(), retrievalTraceHook
                    ));
                }
                if (webEnabled) {
                    activeTools.add(new AgentRetrievalTools.WebTools(
                            retrievalToolClient, ctx.emitThoughtStep(), ctx.emitCitation(), retrievalTraceHook
                    ));
                }
            } else {
                if (docEnabled) {
                    AgentRetrievalTools.DocTools docTools = new AgentRetrievalTools.DocTools(
                            retrievalToolClient, kbIds, docIds, ctx.sessionId(),
                            ctx.emitThoughtStep(), ctx.emitCitation(), retrievalTraceHook
                    );
                    preRetrievedContext.append("【知识库/附件检索结果】\n")
                            .append(docTools.searchDocs(req.message())).append("\n");
                }
                if (webEnabled) {
                    AgentRetrievalTools.WebTools webTools = new AgentRetrievalTools.WebTools(
                            retrievalToolClient, ctx.emitThoughtStep(), ctx.emitCitation(), retrievalTraceHook
                    );
                    preRetrievedContext.append("【联网搜索结果】\n")
                            .append(webTools.webSearch(req.message())).append("\n");
                }
            }
        }
        return new PreparedToolBundle(
                activeTools, businessTools, authorizedSkills,
                loadedSkillInstructions.toString(), preRetrievedContext.toString()
        );
    }

    /**
     * 安全持久化思考链步骤与引用来源 JSONB，失败时仅记告警不影响 SSE 结束。
     *
     * @param messageId     助手消息主键 ID
     * @param stepsMap      收集到的思考链步骤映射
     * @param citationsList 收集到的引用来源列表
     */
    private void persistRichMetadataSafely(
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
}
