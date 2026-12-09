package com.cudx.agent.runtime.api;

import com.cudx.agent.common.api.ApiResponse;
import com.cudx.agent.common.dto.CitationItem;
import com.cudx.agent.common.dto.ModelRuntimeConfig;
import com.cudx.agent.runtime.model.DynamicChatModelFactory;
import com.cudx.agent.runtime.model.ThinkingStreamParser;
import com.cudx.agent.runtime.nacos.NacosAiRegistryClient;
import com.cudx.agent.runtime.session.SessionService;
import com.cudx.agent.runtime.tool.AgentRetrievalTools;
import com.cudx.agent.runtime.tool.NacosSkillTools;
import com.cudx.agent.runtime.tool.RetrievalToolClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Agent 对话与会话管理 REST/SSE 控制器。
 * <p>
 * 提供会话增删查、历史消息读取、SSE 流式对话（对齐前端 vue-element-plus-x 事件协议）以及运行中任务主动中止。
 */
@Slf4j
@RestController
@RequestMapping("/api/v1")
public class AgentChatController {

    private final DynamicChatModelFactory modelFactory;
    private final SessionService sessionService;
    private final RetrievalToolClient retrievalToolClient;
    private final NacosAiRegistryClient nacosAiRegistryClient;
    /** 记录运行中的流式订阅句柄，支持前端按 runId 主动停止生成 */
    private final Map<String, Disposable> activeRuns = new ConcurrentHashMap<>();

    public AgentChatController(DynamicChatModelFactory modelFactory,
                               SessionService sessionService,
                               RetrievalToolClient retrievalToolClient,
                               NacosAiRegistryClient nacosAiRegistryClient) {
        this.modelFactory = modelFactory;
        this.sessionService = sessionService;
        this.retrievalToolClient = retrievalToolClient;
        this.nacosAiRegistryClient = nacosAiRegistryClient;
    }

    /**
     * 发起流式对话请求体。
     * 注意：Spring Boot 4.x（Jackson 3）默认开启 FAIL_ON_NULL_FOR_PRIMITIVES，
     * 可选布尔字段需使用包装类型 {@link Boolean}，避免前端缺省传参时触发 400 反序列化失败。
     */
    public record ChatStreamRequest(
            UUID sessionId,
            String message,
            UUID modelId,
            Boolean enableWebSearch,
            List<UUID> knowledgeBaseIds,
            List<UUID> attachmentDocIds,
            List<String> mentionedSkills,
            String promptKey
    ) {}

    /** 创建会话请求体 */
    public record CreateSessionRequest(String title, UUID modelId) {}

    /** 更新会话绑定模型请求体 */
    public record UpdateSessionModelRequest(UUID modelId) {}

    /** 更新会话属性（重命名 / 置顶）请求体 */
    public record UpdateSessionRequest(String title, Boolean pinned) {}

    /** 获取会话列表 */
    @GetMapping("/sessions")
    public ApiResponse<List<Map<String, Object>>> listSessions() {
        return ApiResponse.ok(sessionService.listSessions());
    }

    /** 创建新会话 */
    @PostMapping("/sessions")
    public ApiResponse<Map<String, Object>> createSession(@RequestBody(required = false) CreateSessionRequest req) {
        String title = req != null ? req.title() : "新对话";
        UUID modelId = req != null ? req.modelId() : null;
        return ApiResponse.ok(Map.of("id", sessionService.createSession(title, modelId)));
    }

    /** 更新指定会话属性（支持重命名与置顶/取消置顶） */
    @PatchMapping("/sessions/{id}")
    public ApiResponse<Void> updateSession(@PathVariable("id") UUID id, @RequestBody UpdateSessionRequest req) {
        if (req != null) {
            if (req.title() != null) {
                sessionService.renameSession(id, req.title());
            }
            if (req.pinned() != null) {
                sessionService.updateSessionPin(id, req.pinned());
            }
        }
        return ApiResponse.ok();
    }

    /** 更新指定会话绑定的模型 */
    @PatchMapping("/sessions/{id}/model")
    public ApiResponse<Void> updateSessionModel(@PathVariable("id") UUID id, @RequestBody UpdateSessionModelRequest req) {
        sessionService.updateSessionModel(id, req.modelId());
        return ApiResponse.ok();
    }

    /** 删除指定会话 */
    @DeleteMapping("/sessions/{id}")
    public ApiResponse<Void> deleteSession(@PathVariable("id") UUID id) {
        sessionService.deleteSession(id);
        return ApiResponse.ok();
    }

    /** 获取指定会话的历史消息 */
    @GetMapping("/sessions/{id}/messages")
    public ApiResponse<List<Map<String, Object>>> listMessages(@PathVariable("id") UUID id) {
        return ApiResponse.ok(sessionService.listMessages(id));
    }

    /** 获取指定会话的累计 Token 消耗统计（输入 / 输出 / 缓存） */
    @GetMapping("/sessions/{id}/usage")
    public ApiResponse<Map<String, Long>> getSessionUsage(@PathVariable("id") UUID id) {
        return ApiResponse.ok(sessionService.getSessionTokenUsage(id));
    }

    /** 主动中止指定 runId 对应的流式生成任务 */
    @PostMapping("/chat/{runId}/cancel")
    public ApiResponse<Void> cancelRun(@PathVariable("runId") String runId) {
        Disposable disposable = activeRuns.remove(runId);
        if (disposable != null && !disposable.isDisposed()) {
            disposable.dispose();
        }
        return ApiResponse.ok();
    }

    /**
     * 发起 SSE 流式对话。
     * <p>
     * 依次推送 {@code ack}（服务端签收回执）-> {@code meta} -> {@code thought_step} -> {@code text_delta} -> {@code done/error} 事件，
     * 使用 JDK 21 虚拟线程异步驱动，避免阻塞 Web 容器线程。
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(@RequestBody ChatStreamRequest req) {
        SseEmitter emitter = new SseEmitter(600_000L);
        String runId = UUID.randomUUID().toString();
        Instant receivedAt = Instant.now();

        // 首次发送消息时自动创建会话并截取前 24 字作为标题；已有会话则同步最新选择的模型绑定
        UUID sessionId;
        if (req.sessionId() != null) {
            sessionId = req.sessionId();
            if (req.modelId() != null) {
                sessionService.updateSessionModel(sessionId, req.modelId());
            }
        } else {
            sessionId = sessionService.createSession(truncateTitle(req.message()), req.modelId());
        }

        // 预先落盘用户消息与占位的助手流式消息
        UUID userMsgId = sessionService.saveMessage(sessionId, "USER", req.message(), "DONE");
        UUID assistantMsgId = sessionService.saveMessage(sessionId, "ASSISTANT", "", "STREAMING");

        // 立即发送服务端签收回执（ack），在调用下游模型前即向前端证明消息已送达并开始处理
        log.info("Received chat stream request: runId={}, sessionId={}, modelId={}, webSearch={}",
                runId, sessionId, req.modelId(), Boolean.TRUE.equals(req.enableWebSearch()));
        sendEvent(emitter, "ack", Map.of(
                "runId", runId,
                "sessionId", sessionId.toString(),
                "userMessageId", userMsgId.toString(),
                "assistantMessageId", assistantMsgId.toString(),
                "receivedAt", receivedAt.toString(),
                "status", "RECEIVED",
                "message", "服务端已收到消息，正在处理中..."
        ));
        sendEvent(emitter, "thought_step", Map.of(
                "stepId", "server-ack",
                "type", "SYSTEM",
                "title", "服务端已签收消息，开始调度处理",
                "status", "SUCCESS"
        ));
        sendEvent(emitter, "thought_step", Map.of(
                "stepId", "model-route",
                "type", "MODEL",
                "title", "正在解析模型配置与路由...",
                "status", "RUNNING"
        ));

        Thread.startVirtualThread(() -> {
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
                // 1. 解析运行期模型配置并通知前端元信息与路由节点
                ModelRuntimeConfig cfg = modelFactory.fetchRuntimeConfig(req.modelId());
                sendEvent(emitter, "meta", Map.of(
                        "runId", runId,
                        "sessionId", sessionId.toString(),
                        "messageId", assistantMsgId.toString(),
                        "modelName", cfg.displayName()
                ));
                sendEvent(emitter, "thought_step", Map.of(
                        "stepId", "model-route",
                        "type", "MODEL",
                        "title", "已路由至模型: " + cfg.displayName() + " (" + cfg.providerType() + ")",
                        "status", "SUCCESS"
                ));
                sendEvent(emitter, "thought_step", Map.of(
                        "stepId", "llm-generate",
                        "type", "LLM",
                        "title", "模型正在思考并生成回复...",
                        "status", "RUNNING"
                ));

                // 2. 构建流式思考过程与正文分离器（兼容原生 metadata 与内联 <think> / think\n 标签）
                ThinkingStreamParser parser = new ThinkingStreamParser(
                        thinkingDelta -> {
                            if (!thinkingStarted[0]) {
                                thinkingStarted[0] = true;
                                sendEvent(emitter, "thought_step", Map.of(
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
                                sendEvent(emitter, "thought_step", Map.of(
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

                // 3. 动态实例化 ChatModel，按需挂载 Nacos 3.3 Skill / Prompt 与检索工具
                ChatModel chatModel = modelFactory.createChatModel(cfg);
                ChatClient chatClient = ChatClient.builder(chatModel).build();

                boolean webEnabled = Boolean.TRUE.equals(req.enableWebSearch());
                List<UUID> kbIds = req.knowledgeBaseIds() != null ? req.knowledgeBaseIds() : List.of();
                List<UUID> docIds = req.attachmentDocIds() != null ? req.attachmentDocIds() : List.of();
                boolean docEnabled = !kbIds.isEmpty() || !docIds.isEmpty();

                // 3.1 从 Nacos 3.3 AI Registry 动态拉取已上线 Skill 清单，并加载显式指定的 Prompt / Skill
                List<NacosAiRegistryClient.SkillSummary> onlineSkills = nacosAiRegistryClient.listOnlineSkills();
                String customNacosPrompt = null;
                if (req.promptKey() != null && !req.promptKey().isBlank()) {
                    customNacosPrompt = nacosAiRegistryClient.getPromptTemplate(req.promptKey());
                    if (customNacosPrompt != null) {
                        sendEvent(emitter, "thought_step", Map.of(
                                "stepId", "nacos-prompt",
                                "type", "SKILL",
                                "title", "已加载 Nacos Prompt 模板: " + req.promptKey(),
                                "status", "SUCCESS"
                        ));
                    }
                }
                StringBuilder loadedSkillInstructions = new StringBuilder();
                if (req.mentionedSkills() != null && !req.mentionedSkills().isEmpty()) {
                    for (String skillName : req.mentionedSkills()) {
                        if (skillName == null || skillName.isBlank()) continue;
                        try {
                            NacosAiRegistryClient.SkillDetail detail = nacosAiRegistryClient.getSkillDetail(skillName);
                            loadedSkillInstructions.append("\n\n### 已激活 Skill：").append(detail.name()).append("\n")
                                    .append(detail.skillMdContent());
                            sendEvent(emitter, "thought_step", Map.of(
                                    "stepId", "skill-" + skillName,
                                    "type", "SKILL",
                                    "title", "已激活 Nacos Skill: " + skillName,
                                    "status", "SUCCESS"
                            ));
                        } catch (Exception ex) {
                            log.warn("Failed to preload mentioned skill '{}': {}", skillName, ex.getMessage());
                        }
                    }
                }

                List<Object> activeTools = new ArrayList<>();
                StringBuilder preRetrievedContext = new StringBuilder();
                if (cfg.supportsToolCalling() && !onlineSkills.isEmpty()) {
                    // 渐进式披露：允许模型在需要时自主调用 list_skills / read_skill / read_skill_resource
                    activeTools.add(new NacosSkillTools(
                            nacosAiRegistryClient,
                            step -> sendEvent(emitter, "thought_step", step)
                    ));
                }
                if (webEnabled || docEnabled) {
                    if (cfg.supportsToolCalling()) {
                        if (docEnabled) {
                            activeTools.add(new AgentRetrievalTools.DocTools(
                                    retrievalToolClient, kbIds, docIds, sessionId,
                                    step -> sendEvent(emitter, "thought_step", step),
                                    citation -> sendEvent(emitter, "citation", citation)
                            ));
                        }
                        if (webEnabled) {
                            activeTools.add(new AgentRetrievalTools.WebTools(
                                    retrievalToolClient,
                                    step -> sendEvent(emitter, "thought_step", step),
                                    citation -> sendEvent(emitter, "citation", citation)
                            ));
                        }
                    } else {
                        // 对于不支持原生 Function Calling 的模型，自动降级为前置检索并注入参考上下文
                        if (docEnabled) {
                            AgentRetrievalTools.DocTools docTools = new AgentRetrievalTools.DocTools(
                                    retrievalToolClient, kbIds, docIds, sessionId,
                                    step -> sendEvent(emitter, "thought_step", step),
                                    citation -> sendEvent(emitter, "citation", citation)
                            );
                            preRetrievedContext.append("【知识库/附件检索结果】\n")
                                    .append(docTools.searchDocs(req.message())).append("\n");
                        }
                        if (webEnabled) {
                            AgentRetrievalTools.WebTools webTools = new AgentRetrievalTools.WebTools(
                                    retrievalToolClient,
                                    step -> sendEvent(emitter, "thought_step", step),
                                    citation -> sendEvent(emitter, "citation", citation)
                            );
                            preRetrievedContext.append("【联网搜索结果】\n")
                                    .append(webTools.webSearch(req.message())).append("\n");
                        }
                    }
                }

                String systemPrompt = buildSystemPrompt(
                        !activeTools.isEmpty(),
                        !preRetrievedContext.isEmpty(),
                        onlineSkills,
                        customNacosPrompt,
                        loadedSkillInstructions.toString()
                );
                String userPrompt = preRetrievedContext.isEmpty()
                        ? req.message()
                        : "请结合以下检索到的参考资料回答用户问题，并在回答中标注依据来源：\n\n"
                        + preRetrievedContext
                        + "\n用户问题：" + req.message();

                ChatClient.ChatClientRequestSpec promptSpec = chatClient.prompt()
                        .system(systemPrompt)
                        .user(userPrompt);
                if (!activeTools.isEmpty()) {
                    promptSpec = promptSpec.tools(activeTools.toArray());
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
                                        long cached = extractCachedTokens(usage);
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
                                    sessionService.updateMessage(assistantMsgId, fullText.toString(), fullThinking.toString(), "ERROR");
                                    sendEvent(emitter, "thought_step", Map.of(
                                            "stepId", "llm-generate",
                                            "type", "LLM",
                                            "title", "回复生成异常: " + errMsg,
                                            "status", "ERROR"
                                    ));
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
                                    sessionService.updateMessage(assistantMsgId, fullText.toString(), fullThinking.toString(), turnUsage, "DONE");
                                    Map<String, Long> sessionUsage = sessionService.getSessionTokenUsage(sessionId);
                                    log.info("Chat stream completed: runId={}, sessionId={}, durationMs={}, promptTokens={}, completionTokens={}, cachedTokens={}",
                                            runId, sessionId, durationMs, turnPromptTokens[0], turnCompletionTokens[0], turnCachedTokens[0]);
                                    sendEvent(emitter, "thought_step", Map.of(
                                            "stepId", "llm-generate",
                                            "type", "LLM",
                                            "title", String.format("回复生成完成（耗时 %.1fs）", durationMs / 1000.0),
                                            "status", "SUCCESS"
                                    ));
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
                activeRuns.put(runId, subscription);
                // 连接结束或超时时释放订阅，防止底层模型继续空跑
                emitter.onCompletion(() -> activeRuns.remove(runId));
                emitter.onTimeout(() -> {
                    Disposable d = activeRuns.remove(runId);
                    if (d != null && !d.isDisposed()) d.dispose();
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
            }
        });

        return emitter;
    }

    /**
     * 根据当前对话的工具挂载情况与 Nacos 3.3 AI 资产构造防幻觉系统提示词。
     */
    private String buildSystemPrompt(boolean hasNativeTools,
                                     boolean hasPreRetrievedContext,
                                     List<NacosAiRegistryClient.SkillSummary> onlineSkills,
                                     String customNacosPrompt,
                                     String loadedSkillInstructions) {
        StringBuilder sb = new StringBuilder();
        if (customNacosPrompt != null && !customNacosPrompt.isBlank()) {
            sb.append(customNacosPrompt.trim()).append("\n\n");
        } else {
            sb.append("你是 cudx-agent 通用自主智能助手，回答清晰、准确、简洁。\n");
        }

        sb.append("严格遵守以下规则：\n");
        if (hasNativeTools) {
            sb.append("1. 仅可调用当前系统已为你注册的真实工具（如 search_docs / web_search / web_fetch / list_skills / read_skill），严禁编造不存在的工具；\n");
            sb.append("2. 涉及实时信息、知识库内容或具体 Skill 执行规范时，优先调用对应工具获取事实与指令后再作答；\n");
            sb.append("3. 回答中请清晰引用检索到的关键事实，不要编造未检索到的信息。\n");
        } else if (hasPreRetrievedContext) {
            sb.append("1. 严禁输出 <tool_call>...</tool_call> 标签；\n");
            sb.append("2. 请优先基于用户消息中已提供的检索参考资料作答，若资料不足以回答，请如实说明。\n");
        } else {
            sb.append("1. 当前对话未挂载外部实时工具，严禁凭空编造工具名称或输出 <tool_call>...</tool_call> 标签；\n");
            sb.append("2. 当用户询问天气、新闻、股价等实时信息时，请直接如实说明当前未开启联网搜索，可提示用户开启下方「联网搜索」开关。\n");
        }

        if (onlineSkills != null && !onlineSkills.isEmpty()) {
            sb.append("\n当前已在 Nacos 3.3 AI Registry 上线的可用 Skills（共 ").append(onlineSkills.size()).append(" 个）：\n");
            for (NacosAiRegistryClient.SkillSummary skill : onlineSkills) {
                sb.append("- **").append(skill.name()).append("**：").append(skill.description()).append("\n");
            }
            if (hasNativeTools) {
                sb.append("当用户询问可用 Skill 时可直接列出上述清单；当任务匹配某个 Skill 时，请调用 `read_skill` 读取完整 SKILL.md 指令后再执行。\n");
            }
        }
        if (loadedSkillInstructions != null && !loadedSkillInstructions.isBlank()) {
            sb.append("\n以下为用户本次显式激活的 Skill 完整规范，请严格遵循：").append(loadedSkillInstructions).append("\n");
        }
        return sb.toString();
    }

    /**
     * 从 Spring AI {@link Usage} 原生响应对象中安全提取 Prompt 缓存命中 Token 数。
     * <p>
     * 兼容 OpenAI（{@code promptTokensDetails.cachedTokens}）、DeepSeek（{@code prompt_cache_hit_tokens}）
     * 以及通用 {@code cached_tokens} / {@code cache_read_input_tokens} 字段；Ollama 未提供时返回 0。
     */
    private long extractCachedTokens(Usage usage) {
        Object nativeUsage = usage.getNativeUsage();
        if (nativeUsage == null) {
            return 0L;
        }
        if (nativeUsage instanceof Map<?, ?> map) {
            for (String key : List.of("prompt_cache_hit_tokens", "cached_tokens", "cache_read_input_tokens", "cachedTokens")) {
                if (map.get(key) instanceof Number n) {
                    return n.longValue();
                }
            }
            Object details = map.get("prompt_tokens_details");
            if (details == null) {
                details = map.get("promptTokensDetails");
            }
            if (details instanceof Map<?, ?> dm) {
                Object cached = dm.get("cached_tokens");
                if (cached == null) cached = dm.get("cachedTokens");
                if (cached instanceof Number n) {
                    return n.longValue();
                }
            }
            return 0L;
        }
        // 通过反射兼容强类型 Usage 对象（如 OpenAiApi.Usage.promptTokensDetails().cachedTokens()）
        try {
            var detailsMethod = nativeUsage.getClass().getMethod("promptTokensDetails");
            Object details = detailsMethod.invoke(nativeUsage);
            if (details != null) {
                var cachedMethod = details.getClass().getMethod("cachedTokens");
                Object cached = cachedMethod.invoke(details);
                if (cached instanceof Number n) {
                    return n.longValue();
                }
            }
        } catch (Exception ignored) {
        }
        return 0L;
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
     * 安全发送单条 SSE 事件，忽略客户端主动断开导致的 IOException。
     */
    private void sendEvent(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (IOException ignored) {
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
