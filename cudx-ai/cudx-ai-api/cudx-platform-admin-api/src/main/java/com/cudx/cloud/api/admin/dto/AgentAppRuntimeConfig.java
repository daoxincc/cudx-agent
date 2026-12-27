package com.cudx.cloud.api.admin.dto;

import com.cudx.cloud.api.admin.enums.AgentMode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Agent 应用运行期配置快照 DTO，供 {@code cudx-agent-runtime} 执行对话与编排时加载。
 *
 * @param appId              应用 ID
 * @param appCode            应用编码
 * @param appName            应用名称
 * @param versionId          生效版本 ID
 * @param versionNo          生效版本号
 * @param mode               执行模式（REACT / GRAPH / MULTI_AGENT）
 * @param modelDefinitionId  绑定的默认模型 ID（可为空）
 * @param promptCode         关联 Prompt 模板编码（未绑定模板时为空）
 * @param promptVersionNo    关联 Prompt 版本号（未绑定模板时为 0）
 * @param systemPrompt       最终生效的系统提示词（合并 Prompt 模板与版本覆盖）
 * @param userPromptTemplate 关联 Prompt 的用户提示词模板（支持 {{var}} 占位符）
 * @param promptVariables    关联 Prompt 声明的占位符变量列表
 * @param modelParams        关联 Prompt 的推荐推理参数（如 temperature / topP / maxTokens）
 * @param kbIds              绑定的知识库 ID 列表
 * @param skillNames         绑定的技能名称列表
 * @param toolCodes          绑定的外部业务接口工具编码列表（来自集成中心 endpointCode）
 * @param mcpServerIds       绑定的扩展 MCP 服务标识列表
 * @param memoryEnabled      是否启用三级记忆（长期记忆 + 滚动摘要）
 * @param webSearchEnabled   是否默认开启联网搜索
 * @param openingStatement   开场白文案
 * @param suggestedQuestions 推荐开场问题列表
 * @param contextMaxMessages 历史上下文最大保留消息条数（可为空，为空时跟随运行时默认值）
 * @param contextMaxChars    历史上下文最大保留字符数（可为空，为空时跟随运行时默认值）
 */
public record AgentAppRuntimeConfig(
        UUID appId,
        String appCode,
        String appName,
        UUID versionId,
        int versionNo,
        AgentMode mode,
        UUID modelDefinitionId,
        String promptCode,
        int promptVersionNo,
        String systemPrompt,
        String userPromptTemplate,
        List<String> promptVariables,
        Map<String, Object> modelParams,
        List<UUID> kbIds,
        List<String> skillNames,
        List<String> toolCodes,
        List<String> mcpServerIds,
        boolean memoryEnabled,
        boolean webSearchEnabled,
        String openingStatement,
        List<String> suggestedQuestions,
        Integer contextMaxMessages,
        Integer contextMaxChars
) {
    /**
     * 兼容 21 参构造器：未显式指定上下文窗口覆盖参数时置为 {@code null}。
     */
    public AgentAppRuntimeConfig(
            UUID appId,
            String appCode,
            String appName,
            UUID versionId,
            int versionNo,
            AgentMode mode,
            UUID modelDefinitionId,
            String promptCode,
            int promptVersionNo,
            String systemPrompt,
            String userPromptTemplate,
            List<String> promptVariables,
            Map<String, Object> modelParams,
            List<UUID> kbIds,
            List<String> skillNames,
            List<String> toolCodes,
            List<String> mcpServerIds,
            boolean memoryEnabled,
            boolean webSearchEnabled,
            String openingStatement,
            List<String> suggestedQuestions
    ) {
        this(appId, appCode, appName, versionId, versionNo, mode, modelDefinitionId,
                promptCode, promptVersionNo, systemPrompt, userPromptTemplate, promptVariables,
                modelParams, kbIds, skillNames, toolCodes, mcpServerIds, memoryEnabled,
                webSearchEnabled, openingStatement, suggestedQuestions, null, null);
    }

    /**
     * 规范化紧凑构造，保证集合与文本字段非 null。
     */
    public AgentAppRuntimeConfig {
        promptCode = promptCode != null ? promptCode : "";
        systemPrompt = systemPrompt != null ? systemPrompt : "";
        userPromptTemplate = userPromptTemplate != null ? userPromptTemplate : "";
        promptVariables = promptVariables != null ? List.copyOf(promptVariables) : List.of();
        modelParams = modelParams != null ? Map.copyOf(modelParams) : Map.of();
        kbIds = kbIds != null ? List.copyOf(kbIds) : List.of();
        skillNames = skillNames != null ? List.copyOf(skillNames) : List.of();
        toolCodes = toolCodes != null ? List.copyOf(toolCodes) : List.of();
        mcpServerIds = mcpServerIds != null ? List.copyOf(mcpServerIds) : List.of();
        openingStatement = openingStatement != null ? openingStatement : "";
        suggestedQuestions = suggestedQuestions != null ? List.copyOf(suggestedQuestions) : List.of();
    }
}
