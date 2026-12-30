package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.audit.AuditRiskAssessment;
import com.cudx.cloud.common.audit.AuditRiskAssessor;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.enums.AgentSseEventType;
import com.cudx.cloud.runtime.enums.ChatMessageRole;
import com.cudx.cloud.runtime.enums.ChatMessageStatus;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.runtime.enums.ThoughtStepType;
import com.cudx.cloud.runtime.enums.TraceSourceScene;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.execution.AgentRunCoordinator;
import com.cudx.cloud.runtime.model.DynamicChatModelFactory;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import com.cudx.cloud.runtime.security.TokenQuotaGuard;
import com.cudx.cloud.runtime.service.AgentChatService;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.tool.BusinessIntegrationToolFactory;
import com.cudx.cloud.runtime.tool.RetrievalToolClient;
import com.cudx.cloud.runtime.trace.AgentTraceRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Agent SSE 流式对话编排与运行任务控制服务实现。
 */
@Slf4j
@Service
public class AgentChatServiceImpl implements AgentChatService {

    private static final long SSE_TIMEOUT_MS = 600_000L;
    private static final String DEFAULT_AGENT_CODE = "cudx-agent";

    private final DynamicChatModelFactory modelFactory;
    private final SessionService sessionService;
    private final AuditReporter auditReporter;
    private final TokenQuotaGuard tokenQuotaGuard;
    private final AgentRunCoordinator runCoordinator;
    private final AgentTraceRecorder traceRecorder;
    private final AgentChatContextPreparationSupport contextPreparationSupport;
    private final AgentChatStreamFinalizeSupport streamFinalizeSupport;

    /**
     * 兼容构造方法（默认使用本地运行态协同器，便于单元测试直接实例化）。
     *
     * @param modelFactory                   动态模型工厂
     * @param sessionService                 会话管理服务
     * @param memoryService                  长期记忆服务
     * @param agentAppInternalClient         Agent 应用内部配置客户端
     * @param retrievalToolClient            检索工具内部客户端
     * @param businessIntegrationToolFactory 外部业务接口工具工厂
     * @param nacosAiRegistryClient          AI 技能与模板注册中心客户端
     * @param roleSkillAuthClient            角色技能权限客户端
     * @param auditReporter                  审计事件上报器
     * @param objectMapper                   JSON 序列化器
     * @param contextBuilder                 对话上下文构建器
     * @param tokenQuotaGuard                Token 配额守卫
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
     *
     * @param modelFactory                   动态模型工厂
     * @param sessionService                 会话管理服务
     * @param memoryService                  长期记忆服务
     * @param agentAppInternalClient         Agent 应用内部配置客户端
     * @param retrievalToolClient            检索工具内部客户端
     * @param businessIntegrationToolFactory 外部业务接口工具工厂
     * @param nacosAiRegistryClient          AI 技能与模板注册中心客户端
     * @param roleSkillAuthClient            角色技能权限客户端
     * @param auditReporter                  审计事件上报器
     * @param objectMapper                   JSON 序列化器
     * @param contextBuilder                 对话上下文构建器
     * @param tokenQuotaGuard                Token 配额守卫
     * @param runCoordinator                 运行态协同器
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
     *
     * @param modelFactory                   动态模型工厂
     * @param sessionService                 会话管理服务
     * @param memoryService                  长期记忆服务
     * @param agentAppInternalClient         Agent 应用内部配置客户端
     * @param retrievalToolClient            检索工具内部客户端
     * @param businessIntegrationToolFactory 外部业务接口工具工厂
     * @param nacosAiRegistryClient          AI 技能与模板注册中心客户端
     * @param roleSkillAuthClient            角色技能权限客户端
     * @param auditReporter                  审计事件上报器
     * @param objectMapper                   JSON 序列化器
     * @param contextBuilder                 对话上下文构建器
     * @param tokenQuotaGuard                Token 配额守卫
     * @param runCoordinator                 运行态协同器
     * @param traceRecorderProvider          全链路 Trace 记录器提供者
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
        this.auditReporter = auditReporter;
        this.tokenQuotaGuard = tokenQuotaGuard;
        this.runCoordinator = runCoordinator != null ? runCoordinator : AgentRunCoordinator.localOnly(objectMapper);
        this.traceRecorder = traceRecorderProvider != null && traceRecorderProvider.getIfAvailable() != null
                ? traceRecorderProvider.getIfAvailable()
                : AgentTraceRecorder.noop(objectMapper);
        this.contextPreparationSupport = new AgentChatContextPreparationSupport(
                sessionService,
                agentAppInternalClient,
                retrievalToolClient,
                businessIntegrationToolFactory,
                nacosAiRegistryClient,
                roleSkillAuthClient,
                auditReporter,
                contextBuilder,
                this.traceRecorder
        );
        this.streamFinalizeSupport = new AgentChatStreamFinalizeSupport(
                sessionService,
                memoryService,
                auditReporter,
                objectMapper,
                contextBuilder,
                tokenQuotaGuard,
                this.runCoordinator,
                this.traceRecorder
        );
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
        UUID sessionId = contextPreparationSupport.resolveOrCreateSession(req);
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
     *
     * @param req                   流式对话请求参数
     * @param auditUser             当前已认证用户上下文
     * @param tenantId              租户 ID
     * @param actorId               操作人 ID
     * @param actorName             操作人显示名
     * @param traceId               链路追踪 ID
     * @param userRoles             逗号分隔的用户角色编码串
     * @param runId                 本次流式运行 ID
     * @param sessionId             会话 ID
     * @param userMsgId             用户消息 ID
     * @param assistantMsgId        助手消息 ID
     * @param receivedAt            请求接收时间戳
     * @param promptRisk            用户输入风险评估结果
     * @param emitter               SSE 事件发射器
     * @param collectedThoughtSteps 已收集的思考链步骤映射
     * @param collectedCitations    已收集的引用来源列表
     * @param emitThoughtStep       思考链步骤推送回调
     * @param emitCitation          引用来源推送回调
     */
    record ChatRunContext(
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
     * 初始签收回执事件参数规格。
     *
     * @param emitter         SSE 事件发射器
     * @param runId           本次流式运行 ID
     * @param sessionId       会话 ID
     * @param userMsgId       用户消息 ID
     * @param assistantMsgId  助手消息 ID
     * @param receivedAt      请求接收时间戳
     * @param emitThoughtStep 思考链步骤推送回调
     */
    private record InitialAckSpec(
            SseEmitter emitter,
            String runId,
            UUID sessionId,
            UUID userMsgId,
            UUID assistantMsgId,
            Instant receivedAt,
            Consumer<Map<String, Object>> emitThoughtStep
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
        AgentChatStreamFinalizeSupport.EarlyFinalizeContext earlyCtx =
                new AgentChatStreamFinalizeSupport.EarlyFinalizeContext(ctx, fullText, fullThinking, finalized);
        // 准备阶段取消处理器：通过 CAS 保证全链路仅执行一次终态落库，并在进入流订阅前也能即时响应中止
        Runnable earlyCancelHandler = () -> streamFinalizeSupport.handleEarlyCancel(earlyCtx);
        runCoordinator.bindWorkerThread(ctx.runId(), Thread.currentThread(), earlyCancelHandler);

        try {
            if (runCoordinator.isCancelled(ctx.runId()) || Thread.currentThread().isInterrupted()) {
                earlyCancelHandler.run();
                return;
            }
            // 1. 加载 Agent 应用配置与模型运行期配置
            AgentAppRuntimeConfig appConfig = contextPreparationSupport.loadAgentAppConfig(ctx);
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
            String memoryContext = contextPreparationSupport.recallMemoryWithTrace(ctx, effectiveAgentCode, memoryEnabled);

            // 3. 解析 Prompt 工坊模板与推理参数
            AgentChatContextPreparationSupport.ResolvedPromptConfig promptCfg =
                    contextPreparationSupport.resolvePromptConfig(ctx, appConfig, memoryContext);

            // 4. 装配技能白名单、业务接口工具与检索工具
            AgentChatContextPreparationSupport.PreparedToolBundle tools =
                    contextPreparationSupport.prepareTools(new AgentChatContextPreparationSupport.ToolPrepareContext(
                            ctx, appConfig, cfg, effectiveAgentCode, promptCfg.promptVersion()));

            if (runCoordinator.isCancelled(ctx.runId()) || Thread.currentThread().isInterrupted()) {
                earlyCancelHandler.run();
                return;
            }

            // 5. 构造系统/用户提示词与多轮历史消息，发起流式订阅
            ChatModel chatModel = modelFactory.createChatModel(cfg, promptCfg.modelParams());
            AgentChatContextPreparationSupport.PreparedChatRequest chatRequest =
                    contextPreparationSupport.buildPromptRequest(
                            new AgentChatContextPreparationSupport.PromptRequestBuildContext(
                                    ctx, appConfig, chatModel, promptCfg, tools));

            String agentVerLabel = appConfig != null && appConfig.versionNo() > 0 ? "v" + appConfig.versionNo() : null;
            String llmSpanId = traceRecorder.beginLlmCall(ctx.runId());
            AgentChatStreamFinalizeSupport.StreamSubscribeContext subCtx =
                    new AgentChatStreamFinalizeSupport.StreamSubscribeContext(
                            ctx, cfg, effectiveAgentCode, agentVerLabel, memoryEnabled, promptCfg.promptVersion(),
                            chatRequest.systemPrompt(), chatRequest.userPrompt(), llmSpanId, OffsetDateTime.now(),
                            fullText, fullThinking, finalized
                    );
            streamFinalizeSupport.subscribeChatStream(chatRequest.promptSpec(), subCtx);
        } catch (Exception ex) {
            if (runCoordinator.isCancelled(ctx.runId()) || Thread.currentThread().isInterrupted()) {
                earlyCancelHandler.run();
                return;
            }
            streamFinalizeSupport.handleEarlyExecutionError(earlyCtx, ex);
        }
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
}
