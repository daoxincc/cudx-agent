package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.client.PromptInternalClient;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.dto.PromptRenderRequest;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.api.admin.enums.AiUsageScene;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.api.runtime.dto.AiToolCallRecord;
import com.cudx.cloud.api.runtime.enums.AiCallerModule;
import com.cudx.cloud.api.runtime.enums.AiInvokeMode;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditRiskAssessment;
import com.cudx.cloud.common.audit.AuditRiskAssessor;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.enums.TraceSourceScene;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.model.DynamicChatModelFactory;
import com.cudx.cloud.runtime.model.LlmExecutionSupport;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.TokenQuotaGuard;
import com.cudx.cloud.runtime.service.UnifiedAiExecutionService;
import com.cudx.cloud.runtime.tool.AgentRetrievalTools;
import com.cudx.cloud.runtime.tool.BusinessIntegrationToolFactory;
import com.cudx.cloud.runtime.tool.RetrievalToolClient;
import com.cudx.cloud.runtime.trace.AgentTraceRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 统一无状态 AI 能力同步执行服务实现。
 */
@Slf4j
@Service
public class UnifiedAiExecutionServiceImpl implements UnifiedAiExecutionService {

    private final DynamicChatModelFactory modelFactory;
    private final PromptInternalClient promptInternalClient;
    private final AgentAppInternalClient agentAppInternalClient;
    private final NacosAiRegistryClient aiRegistryClient;
    private final RetrievalToolClient retrievalToolClient;
    private final BusinessIntegrationToolFactory businessToolFactory;
    private final AuditReporter auditReporter;
    private final ObjectMapper objectMapper;
    private final TokenQuotaGuard tokenQuotaGuard;
    private final AgentTraceRecorder traceRecorder;

    /**
     * 兼容九参构造方法（便于既有单元测试直接实例化）。
     */
    public UnifiedAiExecutionServiceImpl(DynamicChatModelFactory modelFactory,
                                         PromptInternalClient promptInternalClient,
                                         AgentAppInternalClient agentAppInternalClient,
                                         NacosAiRegistryClient aiRegistryClient,
                                         RetrievalToolClient retrievalToolClient,
                                         BusinessIntegrationToolFactory businessToolFactory,
                                         AuditReporter auditReporter,
                                         ObjectMapper objectMapper,
                                         TokenQuotaGuard tokenQuotaGuard) {
        this(modelFactory, promptInternalClient, agentAppInternalClient, aiRegistryClient,
                retrievalToolClient, businessToolFactory, auditReporter, objectMapper, tokenQuotaGuard, null);
    }

    /**
     * Spring 自动装配构造方法，注入全链路 Trace 采集器。
     */
    @Autowired
    public UnifiedAiExecutionServiceImpl(DynamicChatModelFactory modelFactory,
                                         PromptInternalClient promptInternalClient,
                                         AgentAppInternalClient agentAppInternalClient,
                                         NacosAiRegistryClient aiRegistryClient,
                                         RetrievalToolClient retrievalToolClient,
                                         BusinessIntegrationToolFactory businessToolFactory,
                                         AuditReporter auditReporter,
                                         ObjectMapper objectMapper,
                                         TokenQuotaGuard tokenQuotaGuard,
                                         ObjectProvider<AgentTraceRecorder> traceRecorderProvider) {
        this.modelFactory = modelFactory;
        this.promptInternalClient = promptInternalClient;
        this.agentAppInternalClient = agentAppInternalClient;
        this.aiRegistryClient = aiRegistryClient;
        this.retrievalToolClient = retrievalToolClient;
        this.businessToolFactory = businessToolFactory;
        this.auditReporter = auditReporter;
        this.objectMapper = objectMapper;
        this.tokenQuotaGuard = tokenQuotaGuard;
        this.traceRecorder = traceRecorderProvider != null && traceRecorderProvider.getIfAvailable() != null
                ? traceRecorderProvider.getIfAvailable()
                : AgentTraceRecorder.noop(objectMapper);
    }

    /** 内部解析后的执行计划快照。 */
    private record ExecutionPlan(
            String agentCode,
            UUID modelDefinitionId,
            String promptVersion,
            String systemPrompt,
            String userPrompt,
            Map<String, Object> modelParams,
            List<UUID> kbIds,
            List<String> toolCodes,
            UUID resolvedAgentAppId,
            UUID resolvedAgentAppVersionId
    ) {
        ExecutionPlan(
                String agentCode,
                UUID modelDefinitionId,
                String promptVersion,
                String systemPrompt,
                String userPrompt,
                Map<String, Object> modelParams,
                List<UUID> kbIds,
                List<String> toolCodes
        ) {
            this(agentCode, modelDefinitionId, promptVersion, systemPrompt, userPrompt,
                    modelParams, kbIds, toolCodes, null, null);
        }
    }

    /** 执行一次无状态 AI 推理，自动串联模型路由、工具挂载、风险评估与审计上报。 */
    @Override
    public AiInvokeResponse invoke(AiInvokeRequest req) {
        if (req == null) {
            // AI 执行请求不能为空
            throw BusinessException.of(RuntimeErrorCode.AI_REQUEST_REQUIRED);
        }
        long startMs = System.currentTimeMillis();
        UserContext userCtx = UserContextHolder.get();
        String tenantId = resolveTenantId(req, userCtx);
        String callerModule = (req.callerModule() != null && !req.callerModule().isBlank())
                ? req.callerModule().trim() : AiCallerModule.INTERNAL.name();
        String refId = (req.callerRefId() != null && !req.callerRefId().isBlank())
                ? req.callerRefId().trim() : UuidV7Util.nextIdString();
        String actorId = (req.actorUserId() != null && !req.actorUserId().isBlank())
                ? req.actorUserId().trim()
                : ((userCtx != null && userCtx.userId() != null && !userCtx.userId().isBlank())
                        ? userCtx.userId() : callerModule.toLowerCase());
        String actorName = (req.actorUsername() != null && !req.actorUsername().isBlank())
                ? req.actorUsername().trim()
                : ((userCtx != null && userCtx.username() != null && !userCtx.username().isBlank())
                        ? userCtx.username() : actorId);
        String runId = UuidV7Util.nextIdString();
        String traceId = AuditReporter.resolveCurrentTraceId();

        AiUsageScene usageScene = AiCallerModule.WORKFLOW.name().equalsIgnoreCase(callerModule)
                ? AiUsageScene.WORKFLOW
                : AiUsageScene.SYSTEM;
        UUID effectiveCostOrgId = req.costOrgId() != null
                ? req.costOrgId()
                : (userCtx != null ? userCtx.activeOrgUuid() : null);
        if (usageScene == AiUsageScene.WORKFLOW) {
            tokenQuotaGuard.assertWorkflowQuotaAvailable(tenantId, effectiveCostOrgId);
        }

        ExecutionPlan plan = resolvePlan(req, tenantId, callerModule);
        AuditRiskAssessment promptRisk = AuditRiskAssessor.assessPrompt(plan.userPrompt());
        // Wave 1 G3：若携带启动时冻结的不可变模型快照 ID，必须严格按快照加载，确保在途实例与回退组合不受后续原地编辑影响
        ModelRuntimeConfig modelCfg = req.modelSnapshotId() != null
                ? modelFactory.fetchRuntimeConfigBySnapshot(req.modelSnapshotId(), tenantId)
                : modelFactory.fetchRuntimeConfig(plan.modelDefinitionId(), tenantId);
        ChatModel chatModel = modelFactory.createChatModel(modelCfg, plan.modelParams());

        OffsetDateTime runStartedAt = OffsetDateTime.now();
        TraceSourceScene sourceScene = usageScene == AiUsageScene.WORKFLOW
                ? TraceSourceScene.WORKFLOW : TraceSourceScene.SYSTEM;
        traceRecorder.startRun(new AgentTraceRecorder.StartRunCommand(
                runId, traceId, tenantId, effectiveCostOrgId,
                actorId, actorName, refId, sourceScene,
                req.agentAppId(), plan.agentCode(), null,
                plan.promptVersion(), modelCfg.modelName(), String.valueOf(modelCfg.providerType()),
                plan.userPrompt(), Map.of("callerModule", callerModule), runStartedAt
        ));

        List<CitationItem> citations = Collections.synchronizedList(new ArrayList<>());
        List<AiToolCallRecord> toolCalls = Collections.synchronizedList(new ArrayList<>());
        List<Object> annotatedTools = new ArrayList<>();
        StringBuilder preRetrievedContext = new StringBuilder();

        boolean enableTools = !Boolean.FALSE.equals(req.enableTools());
        AgentRetrievalTools.TraceHook retrievalTraceHook = new AgentRetrievalTools.TraceHook(
                traceRecorder, runId, traceId, tenantId, effectiveCostOrgId);
        if (!plan.kbIds().isEmpty()) {
            AgentRetrievalTools.DocTools docTools = new AgentRetrievalTools.DocTools(
                    retrievalToolClient, plan.kbIds(), List.of(), null,
                    step -> {}, citations::add, retrievalTraceHook);
            if (enableTools && modelCfg.supportsToolCalling()) {
                annotatedTools.add(docTools);
            } else {
                preRetrievedContext.append("【知识库检索参考资料】\n")
                        .append(docTools.searchDocs(plan.userPrompt())).append("\n\n");
            }
        }

        BusinessIntegrationToolFactory.ToolBuildResult bizTools = BusinessIntegrationToolFactory.ToolBuildResult.EMPTY;
        if (enableTools && modelCfg.supportsToolCalling() && !plan.toolCodes().isEmpty()) {
            Set<String> userRoles = userCtx != null && userCtx.roles() != null ? userCtx.roles() : Set.of();
            boolean isAdmin = userCtx != null && userCtx.admin();
            // P0：发布门禁评测（EVAL_GATE）强制开启工具沙箱模拟模式，保留工具定义与参数校验但零外部写入
            boolean dryRunSimulation = AiCallerModule.EVAL_GATE.name().equalsIgnoreCase(callerModule);
            bizTools = businessToolFactory.buildTools(new BusinessIntegrationToolFactory.ToolBuildContext(
                    tenantId, runId, refId, plan.agentCode(), actorId, actorName, traceId,
                    plan.toolCodes(), userRoles, isAdmin, null, toolCalls::add, dryRunSimulation));
        }

        String finalSystemPrompt = buildFinalSystemPrompt(plan, bizTools.endpoints(), Boolean.TRUE.equals(req.outputJson()));
        String finalUserPrompt = preRetrievedContext.isEmpty()
                ? plan.userPrompt()
                : preRetrievedContext + "任务输入：\n" + plan.userPrompt();

        try {
            ChatClient.ChatClientRequestSpec spec = ChatClient.builder(chatModel).build()
                    .prompt()
                    .system(finalSystemPrompt)
                    .user(finalUserPrompt);
            if (!annotatedTools.isEmpty()) {
                spec = spec.tools(annotatedTools.toArray());
            }
            if (!bizTools.callbacks().isEmpty()) {
                spec = spec.toolCallbacks(bizTools.callbacks());
            }
            ChatClient.ChatClientRequestSpec finalSpec = spec;
            String llmSpanId = traceRecorder.beginLlmCall(runId);
            OffsetDateTime llmStartedAt = OffsetDateTime.now();
            ChatResponse response = executeWithTimeout(finalSpec, 120L);
            OffsetDateTime endedAt = OffsetDateTime.now();
            long durationMs = System.currentTimeMillis() - startMs;
            long llmDurationMs = Math.max(0L, endedAt.toInstant().toEpochMilli() - llmStartedAt.toInstant().toEpochMilli());

            String content = extractContent(response);
            long promptTokens = 0L;
            long completionTokens = 0L;
            long cachedTokens = 0L;
            if (response != null && response.getMetadata() != null && response.getMetadata().getUsage() != null) {
                Usage usage = response.getMetadata().getUsage();
                promptTokens = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0L;
                completionTokens = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0L;
                cachedTokens = LlmExecutionSupport.extractCachedTokens(usage);
            }
            long totalTokens = promptTokens + completionTokens;
            BigDecimal estCost = LlmExecutionSupport.computeEstimatedCost(modelCfg, promptTokens, completionTokens, cachedTokens);
            Map<String, Object> structured = Boolean.TRUE.equals(req.outputJson())
                    ? LlmExecutionSupport.tryParseJsonObject(content, objectMapper)
                    : Map.of();

            reportAudit(new AuditRecordPayload(
                    tenantId, refId, runId, traceId, actorId, actorName, plan.agentCode(),
                    modelCfg, plan.promptVersion(), promptRisk, promptTokens, completionTokens,
                    totalTokens, estCost, durationMs, true, null, finalUserPrompt, content));
            tokenQuotaGuard.recordUsageAsync(new TokenUsageRecordRequest(
                    tenantId,
                    usageScene,
                    effectiveCostOrgId,
                    req.costOrgName(),
                    actorId,
                    actorName,
                    usageScene == AiUsageScene.WORKFLOW ? "WORKFLOW_INSTANCE" : callerModule,
                    refId,
                    req.bizName() != null && !req.bizName().isBlank() ? req.bizName() : plan.agentCode(),
                    runId,
                    traceId,
                    modelCfg.modelDefinitionId(),
                    modelCfg.modelName(),
                    String.valueOf(modelCfg.providerType()),
                    promptTokens,
                    completionTokens,
                    cachedTokens,
                    totalTokens,
                    estCost,
                    durationMs
            ));

            traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    llmSpanId, null, runId, traceId, tenantId, effectiveCostOrgId,
                    TraceSpanType.LLM_CALL,
                    "同步模型推理: " + modelCfg.displayName(),
                    TraceStatus.SUCCESS,
                    llmStartedAt, endedAt, llmDurationMs, llmDurationMs,
                    modelCfg.modelName(), plan.promptVersion(),
                    promptTokens, completionTokens, cachedTokens, estCost,
                    null, false, null, null, null,
                    Map.of("systemPrompt", finalSystemPrompt, "userPrompt", finalUserPrompt),
                    Map.of("content", content),
                    Map.of("providerType", String.valueOf(modelCfg.providerType()))
            ));
            traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    null, null, runId, traceId, tenantId, effectiveCostOrgId,
                    TraceSpanType.FINAL_RESPONSE,
                    "同步执行交付",
                    TraceStatus.SUCCESS,
                    endedAt, endedAt, 0L, llmDurationMs,
                    modelCfg.modelName(), plan.promptVersion(),
                    0L, 0L, 0L, BigDecimal.ZERO,
                    null, false, null, null, null,
                    Map.of("citationCount", citations.size(), "toolCallCount", toolCalls.size()),
                    Map.of("content", content),
                    null
            ));
            traceRecorder.finishRun(new AgentTraceRecorder.FinishRunCommand(
                    runId, plan.agentCode(), null, plan.promptVersion(),
                    modelCfg.modelName(), String.valueOf(modelCfg.providerType()),
                    TraceStatus.SUCCESS, null, content,
                    llmDurationMs, durationMs, promptTokens, completionTokens, cachedTokens, estCost, endedAt
            ));

            return new AiInvokeResponse(
                    runId,
                    modelCfg.modelName(),
                    String.valueOf(modelCfg.providerType()),
                    plan.promptVersion(),
                    content,
                    structured,
                    citations,
                    toolCalls,
                    promptTokens,
                    completionTokens,
                    cachedTokens,
                    totalTokens,
                    estCost,
                    durationMs,
                    plan.resolvedAgentAppId(),
                    plan.agentCode(),
                    plan.resolvedAgentAppVersionId()
            );
        } catch (Exception ex) {
            long durationMs = System.currentTimeMillis() - startMs;
            String errMsg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            log.error("统一 AI 执行失败: runId={}, agentCode={}, error={}", runId, plan.agentCode(), errMsg, ex);
            reportAudit(new AuditRecordPayload(
                    tenantId, refId, runId, traceId, actorId, actorName, plan.agentCode(),
                    modelCfg, plan.promptVersion(), promptRisk, 0L, 0L,
                    0L, BigDecimal.ZERO, durationMs, false, errMsg, finalUserPrompt, null));
            traceRecorder.finishRun(new AgentTraceRecorder.FinishRunCommand(
                    runId, plan.agentCode(), null, plan.promptVersion(),
                    modelCfg.modelName(), String.valueOf(modelCfg.providerType()),
                    TraceStatus.ERROR, errMsg, null,
                    null, durationMs, 0L, 0L, 0L, BigDecimal.ZERO, OffsetDateTime.now()
            ));
            // AI 能力执行失败：{0}
            throw BusinessException.of(RuntimeErrorCode.AI_EXECUTION_FAILED, errMsg);
        }
    }

    /**
     * 在透传上下文的虚拟线程中执行同步模型调用并强制约束最大超时，防止模型挂起拖死上游工作流线程。
     *
     * @param spec           Spring AI 请求规格
     * @param timeoutSeconds 最大允许等待秒数
     * @return 模型响应
     */
    private ChatResponse executeWithTimeout(ChatClient.ChatClientRequestSpec spec, long timeoutSeconds) {
        try (ExecutorService executor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("cudx-ai-sync-call-", 0).factory())) {
            CompletableFuture<ChatResponse> future = CompletableFuture.supplyAsync(
                    UserContextHolder.wrapSupplier(() -> spec.call().chatResponse()),
                    executor
            );
            try {
                return future.get(timeoutSeconds, TimeUnit.SECONDS);
            } catch (TimeoutException ex) {
                future.cancel(true);
                // AI 模型执行超时（超过 {0} 秒）
                throw BusinessException.of(RuntimeErrorCode.AI_EXECUTION_TIMEOUT, timeoutSeconds);
            } catch (InterruptedException ex) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                // AI 模型执行已中断
                throw BusinessException.of(RuntimeErrorCode.AI_EXECUTION_INTERRUPTED);
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                // AI 模型执行异常：{0}
                throw BusinessException.of(RuntimeErrorCode.AI_EXECUTION_EXCEPTION,
                        cause != null ? cause.getMessage() : "");
            }
        }
    }

    /**
     * 按调用模式解析执行计划（提示词、模型、知识库、业务工具与推理参数）。
     *
     * @param req          统一 AI 调用请求
     * @param tenantId     生效租户标识
     * @param callerModule 调用方模块标识
     * @return 解析后的执行计划快照
     */
    private ExecutionPlan resolvePlan(AiInvokeRequest req, String tenantId, String callerModule) {
        AiInvokeMode mode = req.mode() != null ? req.mode() : AiInvokeMode.DIRECT;
        return switch (mode) {
            case PROMPT -> resolvePromptMode(req, tenantId, callerModule);
            case AGENT_APP -> resolveAgentAppMode(req, tenantId);
            case SKILL -> resolveSkillMode(req, callerModule);
            case DIRECT -> resolveDirectMode(req, callerModule);
        };
    }

    /**
     * 解析 PROMPT 模式：从 Prompt 工坊渲染指定版本或线上发布版。
     *
     * @param req          统一 AI 调用请求
     * @param tenantId     生效租户标识
     * @param callerModule 调用方模块标识
     * @return PROMPT 模式执行计划
     */
    private ExecutionPlan resolvePromptMode(AiInvokeRequest req, String tenantId, String callerModule) {
        R<PromptRenderResult> resp = promptInternalClient.render(new PromptRenderRequest(
                tenantId, req.promptCode(), req.promptVersionId(), req.variables()));
        if (resp == null || resp.data() == null) {
            // 无法加载 Prompt 模板：{0}
            throw BusinessException.of(RuntimeErrorCode.PROMPT_TEMPLATE_LOAD_FAILED, req.promptCode());
        }
        PromptRenderResult rendered = resp.data();
        String sys = appendBlock(rendered.renderedSystemPrompt(), req.systemPrompt());
        String user = rendered.renderedUserPrompt();
        if (user == null || user.isBlank()) {
            user = req.userPrompt() != null ? req.userPrompt() : "";
        } else if (req.userPrompt() != null && !req.userPrompt().isBlank()) {
            user = user + "\n\n" + req.userPrompt();
        }
        if (user.isBlank()) {
            user = "请按照系统提示词要求执行分析并输出结果。";
        }
        return new ExecutionPlan(
                callerModule.toLowerCase() + "-prompt",
                req.modelDefinitionId(),
                LlmExecutionSupport.formatPromptVersion(rendered.templateCode(), rendered.versionNo()),
                sys,
                user,
                rendered.modelParams(),
                safeUuidList(req.kbIds()),
                safeStringList(req.toolCodes())
        );
    }

    /**
     * 解析 AGENT_APP 模式：优先按冻结历史版本 ID 加载（按 agentAppCode 调用时同样强制绑定冻结版本），未指定时回退至最新已发布版本。
     *
     * @param req      统一 AI 调用请求
     * @param tenantId 生效租户标识
     * @return AGENT_APP 模式执行计划
     */
    private ExecutionPlan resolveAgentAppMode(AiInvokeRequest req, String tenantId) {
        R<AgentAppRuntimeConfig> resp;
        if (req.agentAppId() != null && req.agentAppVersionId() != null) {
            resp = agentAppInternalClient.getRuntimeConfigByVersion(
                    req.agentAppId(), req.agentAppVersionId(), tenantId);
        } else if (req.agentAppId() != null) {
            resp = agentAppInternalClient.getRuntimeConfig(req.agentAppId(), tenantId, false);
        } else if (req.agentAppCode() != null && !req.agentAppCode().isBlank()) {
            R<AgentAppRuntimeConfig> byCode = agentAppInternalClient.getRuntimeConfigByCode(
                    req.agentAppCode().trim(), tenantId);
            if (req.agentAppVersionId() != null && byCode != null && byCode.data() != null
                    && byCode.data().appId() != null) {
                resp = agentAppInternalClient.getRuntimeConfigByVersion(
                        byCode.data().appId(), req.agentAppVersionId(), tenantId);
            } else {
                resp = byCode;
            }
        } else {
            // AGENT_APP 模式必须指定 agentAppId 或 agentAppCode
            throw BusinessException.of(RuntimeErrorCode.AGENT_APP_IDENTIFIER_REQUIRED);
        }
        if (resp == null || resp.data() == null) {
            // 指定的 Agent 应用不存在或尚未发布
            throw BusinessException.of(RuntimeErrorCode.AGENT_APP_NOT_FOUND_OR_UNPUBLISHED);
        }
        AgentAppRuntimeConfig app = resp.data();
        Map<String, Object> vars = new LinkedHashMap<>();
        if (req.variables() != null) {
            vars.putAll(req.variables());
        }
        if (req.userPrompt() != null && !req.userPrompt().isBlank()) {
            vars.putIfAbsent("input", req.userPrompt());
        }
        String sys = appendBlock(LlmExecutionSupport.applyTemplateVariables(app.systemPrompt(), vars), req.systemPrompt());
        String user;
        if (app.userPromptTemplate() != null && !app.userPromptTemplate().isBlank()) {
            user = LlmExecutionSupport.applyTemplateVariables(app.userPromptTemplate(), vars);
        } else {
            user = req.userPrompt() != null && !req.userPrompt().isBlank()
                    ? req.userPrompt() : "请根据当前上下文完成分析与处理。";
        }
        Set<UUID> mergedKbs = new LinkedHashSet<>(app.kbIds());
        mergedKbs.addAll(safeUuidList(req.kbIds()));
        Set<String> mergedTools = new LinkedHashSet<>(app.toolCodes());
        mergedTools.addAll(safeStringList(req.toolCodes()));

        UUID modelId = req.modelDefinitionId() != null ? req.modelDefinitionId() : app.modelDefinitionId();
        UUID effectiveResolvedVersionId = req.agentAppVersionId() != null
                ? req.agentAppVersionId()
                : app.versionId();
        return new ExecutionPlan(
                app.appCode(),
                modelId,
                LlmExecutionSupport.formatPromptVersion(app.promptCode(), app.promptVersionNo()),
                sys,
                user,
                app.modelParams(),
                new ArrayList<>(mergedKbs),
                new ArrayList<>(mergedTools),
                app.appId(),
                effectiveResolvedVersionId
        );
    }

    /**
     * 解析 SKILL 模式：从技能注册目录读取已上线技能规范。
     *
     * @param req          统一 AI 调用请求
     * @param callerModule 调用方模块标识
     * @return SKILL 模式执行计划
     */
    private ExecutionPlan resolveSkillMode(AiInvokeRequest req, String callerModule) {
        if (req.skillName() == null || req.skillName().isBlank()) {
            // SKILL 模式必须指定技能名称
            throw BusinessException.of(RuntimeErrorCode.SKILL_NAME_REQUIRED);
        }
        String skillName = req.skillName().trim();
        String instruction;
        try {
            NacosAiRegistryClient.SkillDetail detail = aiRegistryClient.getSkillDetail(skillName);
            instruction = detail.skillMdContent() != null && !detail.skillMdContent().isBlank()
                    ? detail.skillMdContent() : ("执行技能：" + skillName);
        } catch (Exception ex) {
            log.warn("加载技能规范失败，回退至基础描述: skillName={}, reason={}", skillName, ex.getMessage());
            instruction = "执行技能：" + skillName;
        }
        String sys = "你正在执行企业技能【" + skillName + "】。请严格遵循以下技能规范并输出清晰结论：\n\n" + instruction;
        sys = appendBlock(sys, req.systemPrompt());
        String user = req.userPrompt() != null && !req.userPrompt().isBlank()
                ? LlmExecutionSupport.applyTemplateVariables(req.userPrompt(), req.variables())
                : "请根据技能规范执行分析。";
        return new ExecutionPlan(
                callerModule.toLowerCase() + "-skill:" + skillName,
                req.modelDefinitionId(),
                "skill:" + skillName,
                sys,
                user,
                Map.of(),
                safeUuidList(req.kbIds()),
                safeStringList(req.toolCodes())
        );
    }

    /**
     * 解析 DIRECT 模式：直接使用调用方传入的提示词并渲染可选变量。
     *
     * @param req          统一 AI 调用请求
     * @param callerModule 调用方模块标识
     * @return DIRECT 模式执行计划
     */
    private ExecutionPlan resolveDirectMode(AiInvokeRequest req, String callerModule) {
        String sys = LlmExecutionSupport.applyTemplateVariables(
                req.systemPrompt() != null ? req.systemPrompt() : "", req.variables());
        String user = LlmExecutionSupport.applyTemplateVariables(
                req.userPrompt() != null ? req.userPrompt() : "", req.variables());
        if (user.isBlank()) {
            user = "请根据当前上下文给出专业处理建议。";
        }
        return new ExecutionPlan(
                callerModule.toLowerCase() + "-direct",
                req.modelDefinitionId(),
                null,
                sys,
                user,
                Map.of(),
                safeUuidList(req.kbIds()),
                safeStringList(req.toolCodes())
        );
    }

    /**
     * 拼装最终系统提示词（附加工具约束与结构化输出要求，不泄露底层基础设施名）。
     *
     * @param plan       执行计划快照
     * @param endpoints  已授权挂载的外部业务接口摘要列表
     * @param outputJson 是否要求模型输出合法 JSON 对象
     * @return 拼装后的系统提示词
     */
    private String buildFinalSystemPrompt(ExecutionPlan plan,
                                          List<IntegrationEndpointSummary> endpoints,
                                          boolean outputJson) {
        StringBuilder sb = new StringBuilder();
        if (plan.systemPrompt() != null && !plan.systemPrompt().isBlank()) {
            sb.append(plan.systemPrompt().trim()).append("\n\n");
        } else {
            sb.append("你是企业智能业务助手，请基于事实与企业规范严谨作答。\n\n");
        }
        if (endpoints != null && !endpoints.isEmpty()) {
            sb.append("你已获授权调用以下业务系统接口工具，需要实时查询或执行业务操作时请优先调用对应工具，严禁编造数据：\n");
            for (IntegrationEndpointSummary ep : endpoints) {
                sb.append("- ").append(BusinessIntegrationToolFactory.toSafeToolName(ep.endpointCode()))
                        .append("（").append(ep.systemName()).append(" · ").append(ep.endpointName()).append("）\n");
            }
            sb.append("\n");
        }
        if (outputJson) {
            sb.append("输出要求：请确保最终回复包含合法的 JSON 对象，以便业务系统自动解析消费。\n");
        }
        return sb.toString();
    }

    /**
     * 从 ChatResponse 中提取回复正文。
     *
     * @param response 模型响应对象
     * @return 回复正文文本，缺失时返回空字符串
     */
    private String extractContent(ChatResponse response) {
        if (response == null || response.getResult() == null) {
            return "";
        }
        AssistantMessage msg = response.getResult().getOutput();
        return msg != null && msg.getText() != null ? msg.getText() : "";
    }

    /** 审计上报载荷参数对象。 */
    private record AuditRecordPayload(
            String tenantId,
            String sessionId,
            String runId,
            String traceId,
            String actorId,
            String actorName,
            String agentCode,
            ModelRuntimeConfig modelCfg,
            String promptVersion,
            AuditRiskAssessment risk,
            long promptTokens,
            long completionTokens,
            long totalTokens,
            BigDecimal estimatedCost,
            long durationMs,
            boolean success,
            String errorMessage,
            String inputText,
            String outputText
    ) {}

    /**
     * 上报统一 LLM_CALL 审计轨迹。
     *
     * @param p 审计上报载荷参数对象
     */
    private void reportAudit(AuditRecordPayload p) {
        try {
            AuditRiskLevel level = p.success()
                    ? p.risk().level()
                    : AuditRiskAssessor.max(p.risk().level(), AuditRiskLevel.MEDIUM);
            auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                    p.tenantId(), p.sessionId(), p.runId(), "llm-call",
                    AgentAuditEventType.LLM_CALL.name(),
                    p.traceId(), p.actorId(), p.actorName(), p.agentCode(),
                    null, null, null, null,
                    null, null, null, level,
                    p.modelCfg().displayName(), p.promptVersion(),
                    Map.of("providerType", String.valueOf(p.modelCfg().providerType())),
                    (int) p.promptTokens(), (int) p.completionTokens(), (int) p.totalTokens(),
                    p.estimatedCost(), p.durationMs(),
                    p.success() ? AuditStatus.SUCCESS : AuditStatus.FAILED,
                    p.errorMessage(),
                    null, null, null, null,
                    p.risk().guardrailType(), false, p.risk().detail(),
                    p.inputText(), p.outputText()
            ));
        } catch (Exception ex) {
            log.warn("上报无状态 AI 审计事件失败: runId={}, reason={}", p.runId(), ex.getMessage());
        }
    }

    /**
     * 解析生效租户标识。
     *
     * @param req     统一 AI 调用请求
     * @param userCtx 当前线程用户上下文
     * @return 生效的租户标识
     */
    private String resolveTenantId(AiInvokeRequest req, UserContext userCtx) {
        if (req.tenantId() != null && !req.tenantId().isBlank()) {
            return req.tenantId().trim();
        }
        if (userCtx != null && userCtx.tenantId() != null && !userCtx.tenantId().isBlank()) {
            return userCtx.tenantId().trim();
        }
        return TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 安全拼接两段非空提示词文本。
     *
     * @param base  基础提示词文本
     * @param extra 附加提示词文本
     * @return 拼接后的提示词文本
     */
    private String appendBlock(String base, String extra) {
        String a = base != null ? base.trim() : "";
        String b = extra != null ? extra.trim() : "";
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        return a + "\n\n" + b;
    }

    /**
     * 空安全 UUID 列表复制。
     *
     * @param list 原始 UUID 列表
     * @return 非空 UUID 列表
     */
    private List<UUID> safeUuidList(List<UUID> list) {
        return list != null ? list : List.of();
    }

    /**
     * 空安全字符串列表复制。
     *
     * @param list 原始字符串列表
     * @return 非空字符串列表
     */
    private List<String> safeStringList(List<String> list) {
        return list != null ? list : List.of();
    }
}
