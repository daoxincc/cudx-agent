package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.runtime.enums.ThoughtStepType;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.model.LlmExecutionSupport;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import com.cudx.cloud.runtime.service.AgentChatService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.tool.AgentRetrievalTools;
import com.cudx.cloud.runtime.tool.BusinessIntegrationToolFactory;
import com.cudx.cloud.runtime.tool.NacosSkillTools;
import com.cudx.cloud.runtime.tool.RetrievalToolClient;
import com.cudx.cloud.runtime.trace.AgentTraceRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Agent 流式对话上下文准备协作者：负责会话解析创建、应用运行期配置加载、Prompt 装配及业务与检索工具组装。
 */
@Slf4j
final class AgentChatContextPreparationSupport {

    private final SessionService sessionService;
    private final AgentAppInternalClient agentAppInternalClient;
    private final RetrievalToolClient retrievalToolClient;
    private final BusinessIntegrationToolFactory businessIntegrationToolFactory;
    private final NacosAiRegistryClient nacosAiRegistryClient;
    private final RoleSkillAuthClient roleSkillAuthClient;
    private final AuditReporter auditReporter;
    private final AgentChatContextBuilder contextBuilder;
    private final AgentTraceRecorder traceRecorder;

    /**
     * 构造对话上下文准备协作者。
     *
     * @param sessionService                 会话管理服务
     * @param agentAppInternalClient         Agent 应用内部配置客户端
     * @param retrievalToolClient            检索工具内部客户端
     * @param businessIntegrationToolFactory 外部业务接口工具工厂
     * @param nacosAiRegistryClient          AI 技能与模板注册中心客户端
     * @param roleSkillAuthClient            角色技能权限客户端
     * @param auditReporter                  审计事件上报器
     * @param contextBuilder                 对话上下文构建器
     * @param traceRecorder                  全链路 Trace 记录器
     */
    AgentChatContextPreparationSupport(
            SessionService sessionService,
            AgentAppInternalClient agentAppInternalClient,
            RetrievalToolClient retrievalToolClient,
            BusinessIntegrationToolFactory businessIntegrationToolFactory,
            NacosAiRegistryClient nacosAiRegistryClient,
            RoleSkillAuthClient roleSkillAuthClient,
            AuditReporter auditReporter,
            AgentChatContextBuilder contextBuilder,
            AgentTraceRecorder traceRecorder
    ) {
        this.sessionService = sessionService;
        this.agentAppInternalClient = agentAppInternalClient;
        this.retrievalToolClient = retrievalToolClient;
        this.businessIntegrationToolFactory = businessIntegrationToolFactory;
        this.nacosAiRegistryClient = nacosAiRegistryClient;
        this.roleSkillAuthClient = roleSkillAuthClient;
        this.auditReporter = auditReporter;
        this.contextBuilder = contextBuilder;
        this.traceRecorder = traceRecorder;
    }

    /**
     * 解析后的 Prompt 与模型参数快照。
     *
     * @param customPrompt       解析并拼接记忆后的自定义系统提示词
     * @param userPromptTemplate 用户提示词模板
     * @param modelParams        推荐模型推理参数
     * @param promptVersion      生效的 Prompt 版本标识
     * @param mergedVars         合并后的模板变量集合
     */
    record ResolvedPromptConfig(
            String customPrompt,
            String userPromptTemplate,
            Map<String, Object> modelParams,
            String promptVersion,
            Map<String, Object> mergedVars
    ) {}

    /**
     * 已装配工具与降级前置检索上下文。
     *
     * @param activeTools             已激活的原生工具对象列表
     * @param businessTools           已构建的外部业务接口工具结果
     * @param authorizedSkills        当前角色已授权的技能摘要列表
     * @param loadedSkillInstructions 显式预加载的技能规范说明
     * @param preRetrievedContext     非工具调用模型的前置检索参考资料
     */
    record PreparedToolBundle(
            List<Object> activeTools,
            BusinessIntegrationToolFactory.ToolBuildResult businessTools,
            List<NacosAiRegistryClient.SkillSummary> authorizedSkills,
            String loadedSkillInstructions,
            String preRetrievedContext
    ) {}

    /**
     * 工具装配阶段输入上下文。
     *
     * @param runCtx             本轮对话运行上下文
     * @param appConfig          Agent 应用运行期配置快照
     * @param cfg                生效的模型运行期配置
     * @param effectiveAgentCode 生效的 Agent 编码
     * @param auditPromptVersion 审计记录用 Prompt 版本标识
     */
    record ToolPrepareContext(
            AgentChatServiceImpl.ChatRunContext runCtx,
            AgentAppRuntimeConfig appConfig,
            ModelRuntimeConfig cfg,
            String effectiveAgentCode,
            String auditPromptVersion
    ) {}

    /**
     * 对话请求规格构造输入上下文。
     *
     * @param runCtx    本轮对话运行上下文
     * @param appConfig Agent 应用运行期配置快照
     * @param chatModel 已创建的聊天模型实例
     * @param promptCfg 解析后的 Prompt 与模型参数快照
     * @param tools     已装配的工具包与前置检索上下文
     */
    record PromptRequestBuildContext(
            AgentChatServiceImpl.ChatRunContext runCtx,
            AgentAppRuntimeConfig appConfig,
            ChatModel chatModel,
            ResolvedPromptConfig promptCfg,
            PreparedToolBundle tools
    ) {}

    /**
     * 已构造的 Spring AI 对话请求规格与最终提示词快照。
     *
     * @param promptSpec   Spring AI 请求规格
     * @param systemPrompt 最终发送给模型的系统提示词
     * @param userPrompt   最终发送给模型的用户提示词
     */
    record PreparedChatRequest(
            ChatClient.ChatClientRequestSpec promptSpec,
            String systemPrompt,
            String userPrompt
    ) {}

    /**
     * 校验或创建对话会话。
     *
     * @param req 流式对话请求
     * @return 会话 ID
     */
    UUID resolveOrCreateSession(AgentChatService.ChatStreamRequest req) {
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
     * 加载可选的 Agent 应用运行期配置快照。
     *
     * @param ctx 对话运行上下文
     * @return Agent 应用配置，未指定或加载失败时返回 {@code null}
     */
    AgentAppRuntimeConfig loadAgentAppConfig(AgentChatServiceImpl.ChatRunContext ctx) {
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
     * 召回长期语义记忆与会话摘要，并在启用记忆时记录 {@code MEMORY_RECALL} Trace Span。
     *
     * @param ctx                对话运行上下文
     * @param effectiveAgentCode 生效的 Agent 编码
     * @param memoryEnabled      是否启用长期记忆
     * @return 召回的记忆上下文文本（未启用或未命中时为空串）
     */
    String recallMemoryWithTrace(
            AgentChatServiceImpl.ChatRunContext ctx,
            String effectiveAgentCode,
            boolean memoryEnabled
    ) {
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
        return memoryContext;
    }

    /**
     * 构造系统提示词、用户提示词、多轮历史消息及 Spring AI 请求规格。
     *
     * @param buildCtx 对话请求规格构造输入上下文
     * @return 已构造的对话请求规格与提示词快照
     */
    PreparedChatRequest buildPromptRequest(PromptRequestBuildContext buildCtx) {
        AgentChatServiceImpl.ChatRunContext ctx = buildCtx.runCtx();
        AgentAppRuntimeConfig appConfig = buildCtx.appConfig();
        ResolvedPromptConfig promptCfg = buildCtx.promptCfg();
        PreparedToolBundle tools = buildCtx.tools();

        ChatClient chatClient = ChatClient.builder(buildCtx.chatModel()).build();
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
        return new PreparedChatRequest(promptSpec, systemPrompt, userPrompt);
    }

    /**
     * 解析 Prompt 工坊模板、变量替换、记忆拼接与推荐推理参数。
     *
     * @param ctx           对话运行上下文
     * @param appConfig     Agent 应用配置
     * @param memoryContext 召回的记忆上下文
     * @return 解析后的 Prompt 与模型参数配置
     */
    ResolvedPromptConfig resolvePromptConfig(
            AgentChatServiceImpl.ChatRunContext ctx,
            AgentAppRuntimeConfig appConfig,
            String memoryContext
    ) {
        AgentChatService.ChatStreamRequest req = ctx.req();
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
    PreparedToolBundle prepareTools(ToolPrepareContext prepareCtx) {
        AgentChatServiceImpl.ChatRunContext ctx = prepareCtx.runCtx();
        AgentAppRuntimeConfig appConfig = prepareCtx.appConfig();
        ModelRuntimeConfig cfg = prepareCtx.cfg();
        String effectiveAgentCode = prepareCtx.effectiveAgentCode();
        String auditPromptVersion = prepareCtx.auditPromptVersion();
        AgentChatService.ChatStreamRequest req = ctx.req();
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
}
