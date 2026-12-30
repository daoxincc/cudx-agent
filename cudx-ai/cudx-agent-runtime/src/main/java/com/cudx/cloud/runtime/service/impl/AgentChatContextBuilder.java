package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.client.PromptInternalClient;
import com.cudx.cloud.api.admin.dto.PromptRenderRequest;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.enums.ChatMessageRole;
import com.cudx.cloud.runtime.enums.ThoughtStepType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.tool.BusinessIntegrationToolFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Agent 对话上下文构建器：负责 Prompt 工坊模板渲染、记忆召回、系统提示词组装、历史窗口裁剪与原生思考内容提取。
 */
@Slf4j
@Component
public class AgentChatContextBuilder {

    private static final int TITLE_MAX_LENGTH = 24;
    private static final int MIN_CONTEXT_CHARS = 1000;

    private final SessionService sessionService;
    private final MemoryService memoryService;
    private final PromptInternalClient promptInternalClient;
    private final int contextMaxMessages;
    private final int contextMaxChars;

    /**
     * 构造方法，注入会话服务、记忆服务、Prompt 工坊客户端与上下文预算配置。
     *
     * @param sessionService       会话服务
     * @param memoryService        长期记忆服务
     * @param promptInternalClient Prompt 工坊内部客户端
     * @param contextMaxMessages   历史消息最大保留条数
     * @param contextMaxChars      历史消息最大保留字符数
     */
    public AgentChatContextBuilder(
            SessionService sessionService,
            MemoryService memoryService,
            PromptInternalClient promptInternalClient,
            @Value("${cudx.agent.context-max-messages:20}") int contextMaxMessages,
            @Value("${cudx.agent.context-max-chars:24000}") int contextMaxChars
    ) {
        this.sessionService = sessionService;
        this.memoryService = memoryService;
        this.promptInternalClient = promptInternalClient;
        this.contextMaxMessages = Math.max(0, contextMaxMessages);
        this.contextMaxChars = Math.max(MIN_CONTEXT_CHARS, contextMaxChars);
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
    public record SystemPromptContext(
            boolean hasNativeTools,
            boolean hasPreRetrievedContext,
            List<NacosAiRegistryClient.SkillSummary> authorizedSkills,
            List<IntegrationEndpointSummary> authorizedBusinessTools,
            String customPrompt,
            String loadedSkillInstructions
    ) {}

    /**
     * 记忆召回上下文参数。
     *
     * @param tenantId  租户 ID
     * @param userId    用户 ID
     * @param agentCode Agent 编码
     * @param sessionId 会话 ID
     * @param message   本轮用户提问
     */
    public record MemoryRecallRequest(
            String tenantId,
            String userId,
            String agentCode,
            UUID sessionId,
            String message
    ) {}

    /**
     * 召回当前用户的长期语义记忆与会话滚动摘要。
     *
     * @param req             记忆召回请求
     * @param emitThoughtStep 思考链事件回调
     * @return 组装后的记忆上下文文本（无内容时返回空串）
     */
    public String recallMemoryContext(MemoryRecallRequest req, Consumer<Map<String, Object>> emitThoughtStep) {
        StringBuilder memoryContext = new StringBuilder();
        String rollingSummary = sessionService.getRollingSummaryInternal(req.sessionId());
        if (rollingSummary != null && !rollingSummary.isBlank()) {
            memoryContext.append("【本会话早期摘要】\n").append(rollingSummary.trim()).append("\n\n");
        }
        List<LongTermMemoryEntity> recalled = memoryService.recallRelevantMemories(
                req.tenantId(), req.userId(), req.agentCode(), req.message()
        );
        if (!recalled.isEmpty()) {
            memoryContext.append("【用户长期记忆（可个性化参考，勿机械复述）】\n");
            for (LongTermMemoryEntity m : recalled) {
                memoryContext.append("- [").append(m.getCategory()).append("] ").append(m.getContent()).append("\n");
            }
            emitThoughtStep.accept(Map.of(
                    "stepId", "memory-recall",
                    "type", ThoughtStepType.SYSTEM.name(),
                    "title", "已召回 " + recalled.size() + " 条个人长期记忆",
                    "status", TraceStatus.SUCCESS.name()
            ));
        }
        return memoryContext.toString();
    }

    /**
     * 优先从 Prompt 工坊按编码渲染已发布模板（未命中时返回 null 以允许平滑回退）。
     *
     * @param promptCode Prompt 模板编码
     * @param tenantId   租户 ID
     * @param variables  模板变量映射
     * @return 渲染结果，未命中时返回 {@code null}
     */
    public PromptRenderResult resolvePromptFromWorkshop(
            String promptCode,
            String tenantId,
            Map<String, Object> variables
    ) {
        try {
            R<PromptRenderResult> resp = promptInternalClient.render(
                    new PromptRenderRequest(tenantId, promptCode.trim(), null, variables)
            );
            return resp != null ? resp.data() : null;
        } catch (Exception ex) {
            log.debug("Prompt 工坊未命中模板 '{}'，将尝试兜底查询: {}", promptCode, ex.getMessage());
            return null;
        }
    }

    /**
     * 根据当前对话的工具挂载情况与用户角色已授权技能构造系统提示词（严禁暴露底层注册中心实现）。
     *
     * @param ctx 系统提示词构造上下文
     * @return 完整系统提示词文本
     */
    public String buildSystemPrompt(SystemPromptContext ctx) {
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
     *
     * @param output 助手消息输出片段
     * @return 原生思考内容，无则返回 {@code null}
     */
    public String extractNativeThinking(AssistantMessage output) {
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
     *
     * @param sessionId        会话 ID
     * @param currentUserMsgId 当前用户消息 ID（用于排除本轮刚落库的消息）
     * @return 按时间正序排列的历史消息列表
     */
    public List<Message> loadHistoryMessages(UUID sessionId, UUID currentUserMsgId) {
        return loadHistoryMessages(sessionId, currentUserMsgId, null, null);
    }

    /**
     * 加载当前会话的近期已完成历史消息，支持按 Agent 应用配置覆盖最大条数与字符预算。
     *
     * @param sessionId           会话 ID
     * @param currentUserMsgId    当前用户消息 ID（用于排除本轮刚落库的消息）
     * @param maxMessagesOverride 可选历史消息条数上限覆盖（为空时使用全局默认值）
     * @param maxCharsOverride    可选历史消息字符上限覆盖（为空时使用全局默认值）
     * @return 按时间正序排列的历史消息列表
     */
    public List<Message> loadHistoryMessages(
            UUID sessionId,
            UUID currentUserMsgId,
            Integer maxMessagesOverride,
            Integer maxCharsOverride
    ) {
        int effectiveMaxMessages = maxMessagesOverride != null && maxMessagesOverride >= 0
                ? maxMessagesOverride : contextMaxMessages;
        int effectiveMaxChars = maxCharsOverride != null && maxCharsOverride >= MIN_CONTEXT_CHARS
                ? maxCharsOverride : contextMaxChars;
        if (effectiveMaxMessages <= 0) {
            return List.of();
        }
        List<ChatMessageEntity> recent = sessionService.listRecentContextMessages(
                sessionId, currentUserMsgId, effectiveMaxMessages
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
            if (totalChars + content.length() > effectiveMaxChars && !selectedReverse.isEmpty()) {
                break;
            }
            if (ChatMessageRole.USER.name().equalsIgnoreCase(msg.getRole())) {
                selectedReverse.add(new UserMessage(content));
            } else if (ChatMessageRole.ASSISTANT.name().equalsIgnoreCase(msg.getRole())) {
                selectedReverse.add(new AssistantMessage(content));
            } else {
                continue;
            }
            totalChars += content.length();
        }
        Collections.reverse(selectedReverse);
        return selectedReverse;
    }

    /**
     * 从首条用户提问中截取简短会话标题。
     *
     * @param text 用户首轮提问文本
     * @return 截取后的会话标题
     */
    public String truncateTitle(String text) {
        if (text == null || text.isBlank()) {
            return "新对话";
        }
        return text.length() > TITLE_MAX_LENGTH ? text.substring(0, TITLE_MAX_LENGTH) + "..." : text;
    }
}
