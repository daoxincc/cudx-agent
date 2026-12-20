package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.common.audit.AuditRiskAssessment;
import com.cudx.cloud.common.audit.AuditRiskAssessor;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.client.PromptInternalClient;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.dto.PromptRenderRequest;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.model.DynamicChatModelFactory;
import com.cudx.cloud.runtime.model.LlmExecutionSupport;
import com.cudx.cloud.runtime.model.ThinkingStreamParser;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.tool.AgentRetrievalTools;
import com.cudx.cloud.runtime.tool.BusinessIntegrationToolFactory;
import com.cudx.cloud.runtime.tool.NacosSkillTools;
import com.cudx.cloud.runtime.tool.RetrievalToolClient;
import lombok.extern.slf4j.Slf4j;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Agent 对话与会话管理 REST/SSE 控制器。
 * <p>
 * 提供会话增删查、历史消息读取、SSE 流式对话（对齐前端 vue-element-plus-x 事件协议）以及运行中任务主动中止。
 */
@Slf4j
@Tag(name = "智能体对话", description = "会话管理、历史消息查询与 SSE 流式对话")
@RestController
@RequestMapping("/api/v1")
public class AgentChatController {

    private final DynamicChatModelFactory modelFactory;
    private final SessionService sessionService;
    private final MemoryService memoryService;
    private final AgentAppInternalClient agentAppInternalClient;
    private final PromptInternalClient promptInternalClient;
    private final RetrievalToolClient retrievalToolClient;
    private final BusinessIntegrationToolFactory businessIntegrationToolFactory;
    private final NacosAiRegistryClient nacosAiRegistryClient;
    private final RoleSkillAuthClient roleSkillAuthClient;
    private final AuditReporter auditReporter;
    private final ObjectMapper objectMapper;
    private final int contextMaxMessages;
    private final int contextMaxChars;
    /** 运行中流式任务句柄与归属元信息，用于防止跨用户中止他人生成任务 */
    private record ActiveRun(String tenantId, String userId, Disposable disposable) {}

    /** 记录运行中的流式订阅句柄，支持前端按 runId 主动停止生成 */
    private final Map<String, ActiveRun> activeRuns = new ConcurrentHashMap<>();

    /**
     * 构造 Agent 对话与会话管理控制器。
     */
    public AgentChatController(DynamicChatModelFactory modelFactory,
                               SessionService sessionService,
                               MemoryService memoryService,
                               AgentAppInternalClient agentAppInternalClient,
                               PromptInternalClient promptInternalClient,
                               RetrievalToolClient retrievalToolClient,
                               BusinessIntegrationToolFactory businessIntegrationToolFactory,
                               NacosAiRegistryClient nacosAiRegistryClient,
                               RoleSkillAuthClient roleSkillAuthClient,
                               AuditReporter auditReporter,
                               ObjectMapper objectMapper,
                               @Value("${cudx.agent.context-max-messages:20}") int contextMaxMessages,
                               @Value("${cudx.agent.context-max-chars:24000}") int contextMaxChars) {
        this.modelFactory = modelFactory;
        this.sessionService = sessionService;
        this.memoryService = memoryService;
        this.agentAppInternalClient = agentAppInternalClient;
        this.promptInternalClient = promptInternalClient;
        this.retrievalToolClient = retrievalToolClient;
        this.businessIntegrationToolFactory = businessIntegrationToolFactory;
        this.nacosAiRegistryClient = nacosAiRegistryClient;
        this.roleSkillAuthClient = roleSkillAuthClient;
        this.auditReporter = auditReporter;
        this.objectMapper = objectMapper;
        this.contextMaxMessages = Math.max(0, contextMaxMessages);
        this.contextMaxChars = Math.max(1000, contextMaxChars);
    }

    /**
     * 发起流式对话请求体。
     * 注意：Spring Boot 4.x（Jackson 3）默认开启 FAIL_ON_NULL_FOR_PRIMITIVES，
     * 可选布尔字段需使用包装类型 {@link Boolean}，避免前端缺省传参时触发 400 反序列化失败。
     */
    public record ChatStreamRequest(
            UUID sessionId,
            UUID agentAppId,
            String message,
            UUID modelId,
            Boolean enableWebSearch,
            List<UUID> knowledgeBaseIds,
            List<UUID> attachmentDocIds,
            List<String> mentionedSkills,
            String promptKey,
            Map<String, Object> promptVariables
    ) {}

    /** 创建会话请求体 */
    public record CreateSessionRequest(String title, UUID modelId, UUID agentAppId) {}

    /** 更新会话绑定模型请求体 */
    public record UpdateSessionModelRequest(UUID modelId) {}

    /** 更新会话属性（重命名 / 置顶）请求体 */
    public record UpdateSessionRequest(String title, Boolean pinned) {}

    /** 获取会话列表 */
    @GetMapping("/sessions")
    public R<List<Map<String, Object>>> listSessions() {
        return R.ok(sessionService.listSessions());
    }

    /** 创建新会话 */
    @PostMapping("/sessions")
    public R<Map<String, Object>> createSession(@RequestBody(required = false) CreateSessionRequest req) {
        String title = req != null ? req.title() : "新对话";
        UUID modelId = req != null ? req.modelId() : null;
        UUID agentAppId = req != null ? req.agentAppId() : null;
        return R.ok(Map.of("id", sessionService.createSession(title, modelId, agentAppId)));
    }

    /** 更新指定会话属性（支持重命名与置顶/取消置顶） */
    @PatchMapping("/sessions/{id}")
    public R<Void> updateSession(@PathVariable("id") UUID id, @RequestBody UpdateSessionRequest req) {
        if (req != null) {
            if (req.title() != null) {
                sessionService.renameSession(id, req.title());
            }
            if (req.pinned() != null) {
                sessionService.updateSessionPin(id, req.pinned());
            }
        }
        return R.ok();
    }

    /** 更新指定会话绑定的模型 */
    @PatchMapping("/sessions/{id}/model")
    public R<Void> updateSessionModel(@PathVariable("id") UUID id, @RequestBody UpdateSessionModelRequest req) {
        sessionService.updateSessionModel(id, req.modelId());
        return R.ok();
    }

    /** 删除指定会话 */
    @DeleteMapping("/sessions/{id}")
    public R<Void> deleteSession(@PathVariable("id") UUID id) {
        sessionService.deleteSession(id);
        return R.ok();
    }

    /** 获取指定会话的历史消息 */
    @GetMapping("/sessions/{id}/messages")
    public R<List<Map<String, Object>>> listMessages(@PathVariable("id") UUID id) {
        return R.ok(sessionService.listMessages(id));
    }

    /** 获取指定会话的累计 Token 消耗统计（输入 / 输出 / 缓存） */
    @GetMapping("/sessions/{id}/usage")
    public R<Map<String, Long>> getSessionUsage(@PathVariable("id") UUID id) {
        return R.ok(sessionService.getSessionTokenUsage(id));
    }

    /** 主动中止指定 runId 对应的流式生成任务（强校验任务归属，禁止跨用户中止） */
    @PostMapping("/chat/{runId}/cancel")
    public R<Void> cancelRun(@PathVariable("runId") String runId) {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            throw BusinessException.unauthorized("未登录或会话上下文缺失");
        }
        ActiveRun active = activeRuns.get(runId);
        if (active != null) {
            boolean sameOwner = Objects.equals(ctx.tenantId(), active.tenantId())
                    && Objects.equals(ctx.userId(), active.userId());
            if (!sameOwner && !ctx.admin()) {
                throw BusinessException.forbidden("无权中止其他用户的对话生成任务");
            }
            ActiveRun removed = activeRuns.remove(runId);
            if (removed != null && removed.disposable() != null && !removed.disposable().isDisposed()) {
                removed.disposable().dispose();
            }
        }
        return R.ok();
    }

    /**
     * 发起 SSE 流式对话。
     * <p>
     * 依次推送 {@code ack}（服务端签收回执）-> {@code meta} -> {@code thought_step} -> {@code text_delta} -> {@code done/error} 事件，
     * 使用 JDK 21 虚拟线程异步驱动并透传 {@link UserContext}，避免阻塞 Web 容器线程。
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(@RequestBody ChatStreamRequest req) {
        final UserContext auditUser = UserContextHolder.get();
        if (auditUser == null || !auditUser.isAuthenticated() || auditUser.tenantId() == null || auditUser.tenantId().isBlank()) {
            throw BusinessException.unauthorized("未登录或缺少租户上下文");
        }
        final String userRoles = auditUser.roles() != null ? String.join(",", auditUser.roles()) : "";
        SseEmitter emitter = new SseEmitter(600_000L);
        String runId = UuidV7Util.nextIdString();
        Instant receivedAt = Instant.now();
        final String auditTraceId = AuditReporter.resolveCurrentTraceId();
        final String auditActorId = auditUser.userId();
        final String auditActorName = auditUser.username() != null ? auditUser.username() : auditUser.userId();
        final String auditTenantId = auditUser.tenantId().trim();

        // 首次发送消息时自动创建会话并截取前 24 字作为标题；已有会话必须先校验归属防水平越权
        UUID sessionId;
        if (req.sessionId() != null) {
            sessionId = req.sessionId();
            sessionService.assertSessionOwned(sessionId);
            if (req.modelId() != null) {
                sessionService.updateSessionModel(sessionId, req.modelId());
            }
        } else {
            sessionId = sessionService.createSession(truncateTitle(req.message()), req.modelId(), req.agentAppId());
        }

        // 预先落盘用户消息与占位的助手流式消息
        UUID userMsgId = sessionService.saveMessage(sessionId, "USER", req.message(), "DONE");
        UUID assistantMsgId = sessionService.saveMessage(sessionId, "ASSISTANT", "", "STREAMING");

        // 评估本轮用户输入风险等级并上报 Agent 用户输入轨迹
        final AuditRiskAssessment promptRisk = AuditRiskAssessor.assessPrompt(req.message());
        auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                auditTenantId, sessionId.toString(), runId, "user-input", AgentAuditEventType.USER_INPUT.name(),
                auditTraceId, auditActorId, auditActorName, "cudx-agent",
                null, null, null, null,
                null, null, null, promptRisk.level(),
                null, req.promptKey(), null,
                0, 0, 0, java.math.BigDecimal.ZERO, 0L, AuditStatus.SUCCESS, null,
                null, null, null, null,
                promptRisk.guardrailType(), false, promptRisk.detail(),
                req.message(), null
        ));

        // 收集全过程思考链与引用来源，确保流式结束后完整落库，刷新页面 100% 还原
        final Map<String, Map<String, Object>> collectedThoughtSteps = Collections.synchronizedMap(new LinkedHashMap<>());
        final List<Object> collectedCitations = Collections.synchronizedList(new ArrayList<>());
        final java.util.function.Consumer<Map<String, Object>> emitThoughtStep = step -> {
            if (step != null && step.get("stepId") != null) {
                collectedThoughtSteps.put(String.valueOf(step.get("stepId")), step);
            }
            sendEvent(emitter, "thought_step", step);
        };
        final java.util.function.Consumer<CitationItem> emitCitation = citation -> {
            if (citation != null) {
                collectedCitations.add(citation);
            }
            sendEvent(emitter, "citation", citation);
        };

        // 立即发送服务端签收回执（ack），在调用下游模型前即向前端证明消息已送达并开始处理
        log.info("Received chat stream request: runId={}, sessionId={}, agentAppId={}, modelId={}, webSearch={}",
                runId, sessionId, req.agentAppId(), req.modelId(), Boolean.TRUE.equals(req.enableWebSearch()));
        sendEvent(emitter, "ack", Map.of(
                "runId", runId,
                "sessionId", sessionId.toString(),
                "userMessageId", userMsgId.toString(),
                "assistantMessageId", assistantMsgId.toString(),
                "receivedAt", receivedAt.toString(),
                "status", "RECEIVED",
                "message", "服务端已收到消息，正在处理中..."
        ));
        emitThoughtStep.accept(Map.of(
                "stepId", "server-ack",
                "type", "SYSTEM",
                "title", "服务端已签收消息，开始调度处理",
                "status", "SUCCESS"
        ));
        emitThoughtStep.accept(Map.of(
                "stepId", "model-route",
                "type", "MODEL",
                "title", "正在解析模型配置与路由...",
                "status", "RUNNING"
        ));

        Thread.startVirtualThread(() -> {
            UserContextHolder.set(auditUser);
            long startMs = receivedAt.toEpochMilli();
            StringBuilder fullText = new StringBuilder();
            StringBuilder fullThinking = new StringBuilder();
            // 累计本轮对话（含多步工具调用）的输入、输出与缓存 Token 消耗
            final long[] turnPromptTokens = {0L};
            final long[] turnCompletionTokens = {0L};
            final long[] turnCachedTokens = {0L};
            final long[] lastChunkUsageSig = {-1L, -1L, -1L};
            // 标记是否已收到首个思考分片或正文分片，用于精准推进 ThoughtChain 状态文案
            final boolean[] thinkingStarted = {false};
            final boolean[] firstAnswerTokenReceived = {false};
            try {
                // 0. 若指定了 Agent 应用，优先从控制面加载该应用的运行期快照配置
                AgentAppRuntimeConfig appConfig = null;
                if (req.agentAppId() != null) {
                    try {
                        R<AgentAppRuntimeConfig> appResp = agentAppInternalClient.getRuntimeConfig(
                                req.agentAppId(), auditTenantId, false);
                        if (appResp != null && appResp.data() != null) {
                            appConfig = appResp.data();
                            emitThoughtStep.accept(Map.of(
                                    "stepId", "agent-app",
                                    "type", "SYSTEM",
                                    "title", "已加载 Agent 应用: " + appConfig.appName() + " (v" + appConfig.versionNo() + ")",
                                    "status", "SUCCESS"
                            ));
                        }
                    } catch (Exception appEx) {
                        log.warn("加载 Agent 应用配置失败，将回退默认助手模式: appId={}, reason={}", req.agentAppId(), appEx.getMessage());
                    }
                }
                final String effectiveAgentCode = appConfig != null ? appConfig.appCode() : "cudx-agent";
                final boolean memoryEnabled = appConfig == null || appConfig.memoryEnabled();
                UUID effectiveModelId = req.modelId() != null
                        ? req.modelId()
                        : (appConfig != null ? appConfig.modelDefinitionId() : null);

                // 1. 按当前租户解析运行期模型配置并通知前端元信息与路由节点
                ModelRuntimeConfig cfg = modelFactory.fetchRuntimeConfig(effectiveModelId, auditTenantId);
                sendEvent(emitter, "meta", Map.of(
                        "runId", runId,
                        "sessionId", sessionId.toString(),
                        "messageId", assistantMsgId.toString(),
                        "modelName", cfg.displayName()
                ));
                emitThoughtStep.accept(Map.of(
                        "stepId", "model-route",
                        "type", "MODEL",
                        "title", "已路由至模型: " + cfg.displayName() + " (" + cfg.providerType() + ")",
                        "status", "SUCCESS"
                ));
                emitThoughtStep.accept(Map.of(
                        "stepId", "llm-generate",
                        "type", "LLM",
                        "title", "模型正在思考并生成回复...",
                        "status", "RUNNING"
                ));

                // 1.5 召回当前用户的长期语义记忆与会话滚动摘要（若开启记忆）
                StringBuilder memoryContext = new StringBuilder();
                if (memoryEnabled) {
                    String rollingSummary = sessionService.getRollingSummaryInternal(sessionId);
                    if (rollingSummary != null && !rollingSummary.isBlank()) {
                        memoryContext.append("【本会话早期摘要】\n").append(rollingSummary.trim()).append("\n\n");
                    }
                    List<LongTermMemoryEntity> recalled = memoryService.recallRelevantMemories(
                            auditTenantId, auditActorId, effectiveAgentCode, req.message());
                    if (!recalled.isEmpty()) {
                        memoryContext.append("【用户长期记忆（可个性化参考，勿机械复述）】\n");
                        for (LongTermMemoryEntity m : recalled) {
                            memoryContext.append("- [").append(m.getCategory()).append("] ").append(m.getContent()).append("\n");
                        }
                        emitThoughtStep.accept(Map.of(
                                "stepId", "memory-recall",
                                "type", "SYSTEM",
                                "title", "已召回 " + recalled.size() + " 条个人长期记忆",
                                "status", "SUCCESS"
                        ));
                    }
                }

                // 2. 构建流式思考过程与正文分离器（兼容原生 metadata 与内联 <think> / think\n 标签）
                ThinkingStreamParser parser = new ThinkingStreamParser(
                        thinkingDelta -> {
                            if (!thinkingStarted[0]) {
                                thinkingStarted[0] = true;
                                emitThoughtStep.accept(Map.of(
                                        "stepId", "llm-generate",
                                        "type", "LLM",
                                        "title", "模型正在深度思考...",
                                        "status", "RUNNING"
                                ));
                            }
                            fullThinking.append(thinkingDelta);
                            sendEvent(emitter, "thinking", Map.of("delta", thinkingDelta));
                        },
                        answerDelta -> {
                            if (!firstAnswerTokenReceived[0]) {
                                firstAnswerTokenReceived[0] = true;
                                emitThoughtStep.accept(Map.of(
                                        "stepId", "llm-generate",
                                        "type", "LLM",
                                        "title", "模型正在流式输出回复...",
                                        "status", "RUNNING"
                                ));
                            }
                            fullText.append(answerDelta);
                            sendEvent(emitter, "text_delta", Map.of("delta", answerDelta));
                        }
                );

                // 3. 解析 Prompt 工坊模板、推荐推理参数，并按需挂载技能 / 业务接口工具 / 检索工具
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
                    PromptRenderResult rendered = resolvePromptFromWorkshop(req.promptKey(), auditTenantId, mergedVars);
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
                        emitThoughtStep.accept(Map.of(
                                "stepId", "prompt-template",
                                "type", "SKILL",
                                "title", "已加载 Prompt 模板: " + rendered.templateCode() + " (v" + rendered.versionNo() + ")",
                                "status", "SUCCESS"
                        ));
                    } else {
                        String fallbackPrompt = nacosAiRegistryClient.getPromptTemplate(req.promptKey());
                        if (fallbackPrompt != null) {
                            customPrompt = LlmExecutionSupport.applyTemplateVariables(fallbackPrompt, mergedVars);
                            effectivePromptVersion = req.promptKey();
                            emitThoughtStep.accept(Map.of(
                                    "stepId", "prompt-template",
                                    "type", "SKILL",
                                    "title", "已加载 Prompt 模板: " + req.promptKey(),
                                    "status", "SUCCESS"
                            ));
                        }
                    }
                } else if (customPrompt != null) {
                    customPrompt = LlmExecutionSupport.applyTemplateVariables(customPrompt, mergedVars);
                }
                if (!memoryContext.isEmpty()) {
                    customPrompt = (customPrompt != null ? customPrompt + "\n\n" : "") + memoryContext;
                }
                final String auditPromptVersion = effectivePromptVersion;

                ChatModel chatModel = modelFactory.createChatModel(cfg, effectiveModelParams);
                ChatClient chatClient = ChatClient.builder(chatModel).build();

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

                // 3.1 按当前用户角色严格解析可用技能白名单（未授权技能不可见、不可激活、不可被模型调用）
                RoleSkillAuthClient.SkillAccessScope skillScope = roleSkillAuthClient.resolveScope(userRoles);
                List<NacosAiRegistryClient.SkillSummary> authorizedSkills = skillScope.allowedSkillNames().isEmpty()
                        ? List.of()
                        : nacosAiRegistryClient.listOnlineSkills().stream()
                        .filter(s -> skillScope.canUseSkill(s.name()))
                        .toList();

                StringBuilder loadedSkillInstructions = new StringBuilder();
                if (req.mentionedSkills() != null && !req.mentionedSkills().isEmpty()) {
                    for (String skillName : req.mentionedSkills()) {
                        if (skillName == null || skillName.isBlank()) continue;
                        String trimmed = skillName.trim();
                        if (!skillScope.canUseSkill(trimmed)) {
                            log.warn("Blocked unauthorized skill invocation '{}' for roles [{}]", trimmed, userRoles);
                            auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                                    auditTenantId, sessionId.toString(), runId, "guardrail-skill-" + trimmed,
                                    AgentAuditEventType.GUARDRAIL.name(),
                                    auditTraceId, auditActorId, auditActorName, effectiveAgentCode,
                                    null, null, null, null,
                                    trimmed, Map.of("requestedSkill", trimmed, "userRoles", userRoles != null ? userRoles : ""),
                                    null, AuditRiskLevel.HIGH,
                                    cfg.displayName(), auditPromptVersion, null,
                                    0, 0, 0, BigDecimal.ZERO, 0L, AuditStatus.BLOCKED, "未授权技能调用已被拦截",
                                    null, null, null, null,
                                    "UNAUTHORIZED_SKILL", true,
                                    "角色 [" + (userRoles != null ? userRoles : "") + "] 尝试调用未授权技能: " + trimmed,
                                    req.message(), null
                            ));
                            emitThoughtStep.accept(Map.of(
                                    "stepId", "skill-denied-" + trimmed,
                                    "type", "SKILL",
                                    "title", "已拦截未授权技能: " + trimmed,
                                    "status", "ERROR"
                            ));
                            continue;
                        }
                        try {
                            NacosAiRegistryClient.SkillDetail detail = nacosAiRegistryClient.getSkillDetail(trimmed);
                            loadedSkillInstructions.append("\n\n### 已激活技能：").append(detail.name()).append("\n")
                                    .append(detail.skillMdContent());
                            emitThoughtStep.accept(Map.of(
                                    "stepId", "skill-" + trimmed,
                                    "type", "SKILL",
                                    "title", "已激活技能: " + trimmed,
                                    "status", "SUCCESS"
                            ));
                        } catch (Exception ex) {
                            log.warn("Failed to preload mentioned skill '{}': {}", trimmed, ex.getMessage());
                        }
                    }
                }

                // 3.2 按 Agent 绑定的业务接口工具清单与角色白名单构建动态 ToolCallback
                BusinessIntegrationToolFactory.ToolBuildResult businessTools = BusinessIntegrationToolFactory.ToolBuildResult.EMPTY;
                if (cfg.supportsToolCalling() && appConfig != null && !appConfig.toolCodes().isEmpty()) {
                    Set<String> userRoleSet = auditUser.roles() != null ? auditUser.roles() : Set.of();
                    businessTools = businessIntegrationToolFactory.buildTools(
                            new BusinessIntegrationToolFactory.ToolBuildContext(
                                    auditTenantId, runId, sessionId.toString(), effectiveAgentCode,
                                    auditActorId, auditActorName, auditTraceId,
                                    appConfig.toolCodes(), userRoleSet, auditUser.admin(),
                                    emitThoughtStep, null
                            ));
                }

                List<Object> activeTools = new ArrayList<>();
                StringBuilder preRetrievedContext = new StringBuilder();
                if (cfg.supportsToolCalling() && !authorizedSkills.isEmpty()) {
                    activeTools.add(new NacosSkillTools(
                            nacosAiRegistryClient,
                            skillScope.allowedSkillNames(),
                            emitThoughtStep
                    ));
                }
                if (webEnabled || docEnabled) {
                    if (cfg.supportsToolCalling()) {
                        if (docEnabled) {
                            activeTools.add(new AgentRetrievalTools.DocTools(
                                    retrievalToolClient, kbIds, docIds, sessionId,
                                    emitThoughtStep,
                                    emitCitation
                            ));
                        }
                        if (webEnabled) {
                            activeTools.add(new AgentRetrievalTools.WebTools(
                                    retrievalToolClient,
                                    emitThoughtStep,
                                    emitCitation
                            ));
                        }
                    } else {
                        if (docEnabled) {
                            AgentRetrievalTools.DocTools docTools = new AgentRetrievalTools.DocTools(
                                    retrievalToolClient, kbIds, docIds, sessionId,
                                    emitThoughtStep,
                                    emitCitation
                            );
                            preRetrievedContext.append("【知识库/附件检索结果】\n")
                                    .append(docTools.searchDocs(req.message())).append("\n");
                        }
                        if (webEnabled) {
                            AgentRetrievalTools.WebTools webTools = new AgentRetrievalTools.WebTools(
                                    retrievalToolClient,
                                    emitThoughtStep,
                                    emitCitation
                            );
                            preRetrievedContext.append("【联网搜索结果】\n")
                                    .append(webTools.webSearch(req.message())).append("\n");
                        }
                    }
                }

                boolean hasAnyNativeTool = !activeTools.isEmpty() || !businessTools.callbacks().isEmpty();
                String systemPrompt = buildSystemPrompt(new SystemPromptContext(
                        hasAnyNativeTool,
                        !preRetrievedContext.isEmpty(),
                        authorizedSkills,
                        businessTools.endpoints(),
                        customPrompt,
                        loadedSkillInstructions.toString()
                ));
                String effectiveUserInput = !userPromptTemplate.isBlank()
                        ? LlmExecutionSupport.applyTemplateVariables(userPromptTemplate, mergedVars)
                        : req.message();
                String userPrompt = preRetrievedContext.isEmpty()
                        ? effectiveUserInput
                        : "请结合以下检索到的参考资料回答用户问题，并在回答中标注依据来源：\n\n"
                        + preRetrievedContext
                        + "\n用户问题：" + effectiveUserInput;

                List<Message> historyMessages = loadHistoryMessages(sessionId, userMsgId);
                ChatClient.ChatClientRequestSpec promptSpec = chatClient.prompt()
                        .system(systemPrompt);
                if (!historyMessages.isEmpty()) {
                    promptSpec = promptSpec.messages(historyMessages);
                }
                promptSpec = promptSpec.user(userPrompt);
                if (!activeTools.isEmpty()) {
                    promptSpec = promptSpec.tools(activeTools.toArray());
                }
                if (!businessTools.callbacks().isEmpty()) {
                    promptSpec = promptSpec.toolCallbacks(businessTools.callbacks());
                }

                Disposable subscription = promptSpec
                        .stream()
                        .chatResponse()
                        .subscribe(
                                response -> {
                                    if (response == null) {
                                        return;
                                    }
                                    // 提取并累计本轮模型返回的 Token 统计（自动去重同一分片重复上报的 Usage）
                                    if (response.getMetadata() != null && response.getMetadata().getUsage() != null) {
                                        Usage usage = response.getMetadata().getUsage();
                                        long p = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0L;
                                        long c = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0L;
                                        long cached = LlmExecutionSupport.extractCachedTokens(usage);
                                        if ((p > 0 || c > 0 || cached > 0)
                                                && (p != lastChunkUsageSig[0] || c != lastChunkUsageSig[1] || cached != lastChunkUsageSig[2])) {
                                            turnPromptTokens[0] += p;
                                            turnCompletionTokens[0] += c;
                                            turnCachedTokens[0] += cached;
                                            lastChunkUsageSig[0] = p;
                                            lastChunkUsageSig[1] = c;
                                            lastChunkUsageSig[2] = cached;
                                        }
                                    }
                                    if (response.getResult() == null) {
                                        return;
                                    }
                                    AssistantMessage output = response.getResult().getOutput();
                                    if (output == null) {
                                        return;
                                    }
                                    // 3.1 优先提取模型原生思考字段（如 Ollama thinking / OpenAI 兼容 reasoningContent）
                                    String nativeThinking = extractNativeThinking(output);
                                    if (nativeThinking != null && !nativeThinking.isEmpty()) {
                                        if (!thinkingStarted[0]) {
                                            thinkingStarted[0] = true;
                                            sendEvent(emitter, "thought_step", Map.of(
                                                    "stepId", "llm-generate",
                                                    "type", "LLM",
                                                    "title", "模型正在深度思考...",
                                                    "status", "RUNNING"
                                            ));
                                        }
                                        fullThinking.append(nativeThinking);
                                        sendEvent(emitter, "thinking", Map.of("delta", nativeThinking));
                                    }
                                    // 3.2 对文本内容执行内联 <think>...</think> 流式分离
                                    String textChunk = output.getText();
                                    if (textChunk != null && !textChunk.isEmpty()) {
                                        parser.accept(textChunk);
                                    }
                                },
                                err -> {
                                    parser.flush();
                                    activeRuns.remove(runId);
                                    String errMsg = err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName();
                                    log.error("Chat stream failed: runId={}, sessionId={}, error={}", runId, sessionId, errMsg, err);
                                    long errDurationMs = Instant.now().toEpochMilli() - startMs;
                                    auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                                            auditTenantId, sessionId.toString(), runId, "llm-call",
                                            AgentAuditEventType.LLM_CALL.name(),
                                            auditTraceId, auditActorId, auditActorName, "cudx-agent",
                                            null, null, null, null,
                                            null, null, null, AuditRiskAssessor.max(promptRisk.level(), AuditRiskLevel.MEDIUM),
                                            cfg.displayName(), auditPromptVersion, Map.of("providerType", String.valueOf(cfg.providerType())),
                                            (int) turnPromptTokens[0], (int) turnCompletionTokens[0],
                                            (int) (turnPromptTokens[0] + turnCompletionTokens[0]),
                                            java.math.BigDecimal.ZERO, errDurationMs, AuditStatus.FAILED, errMsg,
                                            null, null, null, null,
                                            promptRisk.guardrailType(), false, promptRisk.detail(),
                                            req.message(), fullText.toString()
                                    ));
                                    sessionService.updateMessage(assistantMsgId, fullText.toString(), fullThinking.toString(), "ERROR");
                                    emitThoughtStep.accept(Map.of(
                                            "stepId", "llm-generate",
                                            "type", "LLM",
                                            "title", "回复生成异常: " + errMsg,
                                            "status", "ERROR"
                                    ));
                                    persistRichMetadataSafely(assistantMsgId, collectedThoughtSteps, collectedCitations);
                                    sendEvent(emitter, "error", Map.of("code", 500, "message", errMsg, "recoverable", true));
                                    emitter.complete();
                                },
                                () -> {
                                    parser.flush();
                                    activeRuns.remove(runId);
                                    long durationMs = Instant.now().toEpochMilli() - startMs;
                                    Map<String, Long> turnUsage = Map.of(
                                            "promptTokens", turnPromptTokens[0],
                                            "completionTokens", turnCompletionTokens[0],
                                            "cachedTokens", turnCachedTokens[0]
                                    );
                                    sessionService.updateMessage(new SessionService.MessageUpdateCommand(
                                            assistantMsgId, fullText.toString(), fullThinking.toString(), turnUsage, "DONE"));
                                    Map<String, Long> sessionUsage = sessionService.getSessionTokenUsageInternal(sessionId);
                                    log.info("Chat stream completed: runId={}, sessionId={}, durationMs={}, promptTokens={}, completionTokens={}, cachedTokens={}",
                                            runId, sessionId, durationMs, turnPromptTokens[0], turnCompletionTokens[0], turnCachedTokens[0]);
                                    long totalTk = turnPromptTokens[0] + turnCompletionTokens[0];
                                    BigDecimal estCost = LlmExecutionSupport.computeEstimatedCost(
                                            cfg, turnPromptTokens[0], turnCompletionTokens[0], turnCachedTokens[0]);
                                    auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                                            auditTenantId, sessionId.toString(), runId, "llm-call",
                                            AgentAuditEventType.LLM_CALL.name(),
                                            auditTraceId, auditActorId, auditActorName, effectiveAgentCode,
                                            null, null, null, null,
                                            null, null, null, promptRisk.level(),
                                            cfg.displayName(), auditPromptVersion, Map.of("providerType", String.valueOf(cfg.providerType())),
                                            (int) turnPromptTokens[0], (int) turnCompletionTokens[0], (int) totalTk,
                                            estCost, durationMs, AuditStatus.SUCCESS, null,
                                            null, null, null, null,
                                            promptRisk.guardrailType(), false, promptRisk.detail(),
                                            req.message(), fullText.toString()
                                    ));
                                    emitThoughtStep.accept(Map.of(
                                            "stepId", "llm-generate",
                                            "type", "LLM",
                                            "title", String.format("回复生成完成（耗时 %.1fs）", durationMs / 1000.0),
                                            "status", "SUCCESS"
                                    ));
                                    persistRichMetadataSafely(assistantMsgId, collectedThoughtSteps, collectedCitations);
                                    if (memoryEnabled) {
                                        memoryService.extractAndSaveMemoryAsync(
                                                auditTenantId, auditActorId, effectiveAgentCode, sessionId, req.message());
                                    }
                                    sendEvent(emitter, "done", Map.of(
                                            "finishReason", "stop",
                                            "totalDurationMs", durationMs,
                                            "promptTokens", turnPromptTokens[0],
                                            "completionTokens", turnCompletionTokens[0],
                                            "cachedTokens", turnCachedTokens[0],
                                            "sessionPromptTokens", sessionUsage.getOrDefault("promptTokens", 0L),
                                            "sessionCompletionTokens", sessionUsage.getOrDefault("completionTokens", 0L),
                                            "sessionCachedTokens", sessionUsage.getOrDefault("cachedTokens", 0L)
                                    ));
                                    emitter.complete();
                                }
                        );
                activeRuns.put(runId, new ActiveRun(auditTenantId, auditActorId, subscription));
                // 连接结束、超时或异常断开时释放订阅，防止底层模型继续空跑与资源泄漏
                Runnable cleanupRun = () -> {
                    ActiveRun active = activeRuns.remove(runId);
                    if (active != null && active.disposable() != null && !active.disposable().isDisposed()) {
                        active.disposable().dispose();
                    }
                };
                emitter.onCompletion(cleanupRun);
                emitter.onTimeout(cleanupRun);
                emitter.onError(ex -> {
                    log.debug("SSE chat stream error for runId={}: {}", runId, ex != null ? ex.getMessage() : "unknown");
                    cleanupRun.run();
                });
            } catch (Exception ex) {
                String errMsg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                sessionService.updateMessage(assistantMsgId, fullText.toString(), fullThinking.toString(), "ERROR");
                sendEvent(emitter, "thought_step", Map.of(
                        "stepId", "model-route",
                        "type", "MODEL",
                        "title", "处理失败: " + errMsg,
                        "status", "ERROR"
                ));
                sendEvent(emitter, "error", Map.of("code", 500, "message", errMsg, "recoverable", true));
                emitter.complete();
            } finally {
                UserContextHolder.clear();
            }
        });

        return emitter;
    }

    /**
     * 系统提示词构造上下文参数。
     *
     * @param hasNativeTools          当前对话是否挂载原生 Function Calling 工具
     * @param hasPreRetrievedContext  是否存在降级前置检索上下文
     * @param authorizedSkills        当前用户角色已授权的技能摘要列表
     * @param authorizedBusinessTools 当前对话已挂载且授权的外部业务接口工具列表
     * @param customPrompt            自定义 Prompt 模板内容
     * @param loadedSkillInstructions 已显式激活的技能规范说明文本
     */
    private record SystemPromptContext(
            boolean hasNativeTools,
            boolean hasPreRetrievedContext,
            List<NacosAiRegistryClient.SkillSummary> authorizedSkills,
            List<IntegrationEndpointSummary> authorizedBusinessTools,
            String customPrompt,
            String loadedSkillInstructions
    ) {}

    /**
     * 优先从 Prompt 工坊按编码渲染已发布模板（未命中时返回 null 以允许平滑回退）。
     */
    private PromptRenderResult resolvePromptFromWorkshop(String promptCode,
                                                         String tenantId,
                                                         Map<String, Object> variables) {
        try {
            R<PromptRenderResult> resp = promptInternalClient.render(
                    new PromptRenderRequest(tenantId, promptCode.trim(), null, variables));
            return resp != null ? resp.data() : null;
        } catch (Exception ex) {
            log.debug("Prompt 工坊未命中模板 '{}'，将尝试兜底查询: {}", promptCode, ex.getMessage());
            return null;
        }
    }

    /**
     * 根据当前对话的工具挂载情况与用户角色已授权技能构造系统提示词（严禁暴露底层注册中心实现）。
     */
    private String buildSystemPrompt(SystemPromptContext ctx) {
        boolean hasNativeTools = ctx.hasNativeTools();
        boolean hasPreRetrievedContext = ctx.hasPreRetrievedContext();
        List<NacosAiRegistryClient.SkillSummary> authorizedSkills = ctx.authorizedSkills();
        List<IntegrationEndpointSummary> businessTools = ctx.authorizedBusinessTools();
        String customPrompt = ctx.customPrompt();
        String loadedSkillInstructions = ctx.loadedSkillInstructions();
        StringBuilder sb = new StringBuilder();
        if (customPrompt != null && !customPrompt.isBlank()) {
            sb.append(customPrompt.trim()).append("\n\n");
        } else {
            sb.append("你是 cudx-agent 通用自主智能助手，回答清晰、准确、简洁。\n");
        }

        sb.append("严格遵守以下规则：\n");
        sb.append("0. 严禁向用户透露底层服务注册中心、配置中心或内部基础设施名称（例如 Nacos、AI Registry、微服务内部地址等）；仅可告知和使用当前用户已获授权的技能与业务工具，严禁猜测或提及未授权能力；\n");
        if (hasNativeTools) {
            sb.append("1. 仅可调用当前系统已为你注册的真实工具，严禁编造不存在的工具；\n");
            sb.append("2. 涉及实时信息、业务系统数据、知识库内容或具体技能执行规范时，优先调用对应工具获取事实与指令后再作答；\n");
            sb.append("3. 回答中请清晰引用检索或业务工具返回的关键事实，不要编造未查证的信息。\n");
        } else if (hasPreRetrievedContext) {
            sb.append("1. 严禁输出 <tool_call>...</tool_call> 标签；\n");
            sb.append("2. 请优先基于用户消息中已提供的检索参考资料作答，若资料不足以回答，请如实说明。\n");
        } else {
            sb.append("1. 当前对话未挂载外部实时工具，严禁凭空编造工具名称或输出 <tool_call>...</tool_call> 标签；\n");
            sb.append("2. 当用户询问天气、新闻、股价等实时信息时，请直接如实说明当前未开启联网搜索，可提示用户开启下方「联网搜索」开关。\n");
        }

        if (businessTools != null && !businessTools.isEmpty()) {
            sb.append("\n当前应用已获授权可调用的业务接口工具（共 ").append(businessTools.size()).append(" 个）：\n");
            for (IntegrationEndpointSummary ep : businessTools) {
                sb.append("- **").append(BusinessIntegrationToolFactory.toSafeToolName(ep.endpointCode()))
                        .append("**（").append(ep.systemName()).append(" · ").append(ep.endpointName()).append("）");
                if (ep.description() != null && !ep.description().isBlank()) {
                    sb.append("：").append(ep.description().trim());
                }
                sb.append("\n");
            }
        }

        if (authorizedSkills != null && !authorizedSkills.isEmpty()) {
            sb.append("\n当前用户已获授权可用的技能（共 ").append(authorizedSkills.size()).append(" 个）：\n");
            for (NacosAiRegistryClient.SkillSummary skill : authorizedSkills) {
                sb.append("- **").append(skill.name()).append("**：").append(skill.description()).append("\n");
            }
            if (hasNativeTools) {
                sb.append("当用户询问可用技能时，仅列出上述已授权清单；当任务匹配某个已授权技能时，请调用 `read_skill` 读取完整规范后再执行。\n");
            }
        } else {
            sb.append("\n当前用户角色暂无已授权可用的技能；若用户询问可用技能或请求执行某项技能，请礼貌说明当前角色暂未获得相应技能授权，请联系管理员赋权。\n");
        }
        if (loadedSkillInstructions != null && !loadedSkillInstructions.isBlank()) {
            sb.append("\n以下为用户本次显式激活的已授权技能完整规范，请严格遵循：").append(loadedSkillInstructions).append("\n");
        }
        return sb.toString();
    }

    /**
     * 从 {@link AssistantMessage} 元数据中提取模型原生返回的深度思考内容。
     * 兼容 Ollama（{@code thinking}）与 OpenAI 兼容协议（{@code reasoningContent} / {@code reasoning_content}）。
     */
    private String extractNativeThinking(AssistantMessage output) {
        Map<String, Object> metadata = output.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        for (String key : List.of("thinking", "reasoningContent", "reasoning_content")) {
            Object val = metadata.get(key);
            if (val instanceof String s && !s.isEmpty()) {
                return s;
            }
        }
        return null;
    }

    /**
     * 加载当前会话的近期已完成历史消息，用于构造多轮对话上下文。
     * 在条数上限（{@code contextMaxMessages}）与字符预算（{@code contextMaxChars}）内优先保留最新轮次。
     */
    private List<Message> loadHistoryMessages(UUID sessionId, UUID currentUserMsgId) {
        if (contextMaxMessages <= 0) {
            return List.of();
        }
        List<ChatMessageEntity> recent = sessionService.listRecentContextMessages(
                sessionId, currentUserMsgId, contextMaxMessages
        );
        if (recent.isEmpty()) {
            return List.of();
        }
        List<Message> selectedReverse = new ArrayList<>();
        int totalChars = 0;
        for (int i = recent.size() - 1; i >= 0; i--) {
            ChatMessageEntity msg = recent.get(i);
            String content = msg.getContent();
            if (content == null || content.isBlank()) {
                continue;
            }
            if (totalChars + content.length() > contextMaxChars && !selectedReverse.isEmpty()) {
                break;
            }
            if ("USER".equalsIgnoreCase(msg.getRole())) {
                selectedReverse.add(new UserMessage(content));
            } else if ("ASSISTANT".equalsIgnoreCase(msg.getRole())) {
                selectedReverse.add(new AssistantMessage(content));
            } else {
                continue;
            }
            totalChars += content.length();
        }
        java.util.Collections.reverse(selectedReverse);
        return selectedReverse;
    }

    /**
     * 安全发送单条 SSE 事件，忽略客户端主动断开导致的 IOException。
     */
    private void sendEvent(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (IOException ex) {
            log.debug("Failed to send SSE event '{}' (client may have disconnected): {}", event, ex.getMessage());
        }
    }

    /**
     * 安全持久化思考链步骤与引用来源 JSONB，失败时仅记告警不影响 SSE 结束。
     */
    private void persistRichMetadataSafely(UUID messageId,
                                           Map<String, Map<String, Object>> stepsMap,
                                           List<Object> citationsList) {
        try {
            String stepsJson = objectMapper.writeValueAsString(new ArrayList<>(stepsMap.values()));
            String citationsJson = objectMapper.writeValueAsString(new ArrayList<>(citationsList));
            sessionService.saveMessageRichMetadata(messageId, stepsJson, citationsJson);
        } catch (Exception ex) {
            log.warn("持久化消息思考链与引用元数据失败: messageId={}, reason={}", messageId, ex.getMessage());
        }
    }

    /**
     * 从首条用户提问中截取简短会话标题。
     */
    private String truncateTitle(String text) {
        if (text == null || text.isBlank()) return "新对话";
        return text.length() > 24 ? text.substring(0, 24) + "..." : text;
    }
}
