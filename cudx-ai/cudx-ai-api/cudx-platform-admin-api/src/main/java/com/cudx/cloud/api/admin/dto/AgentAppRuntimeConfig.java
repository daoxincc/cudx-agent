package com.cudx.cloud.api.admin.dto;

import com.cudx.cloud.api.admin.enums.AgentMode;

import java.util.List;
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
 * @param systemPrompt       最终生效的系统提示词（合并 Prompt 模板与版本覆盖）
 * @param kbIds              绑定的知识库 ID 列表
 * @param skillNames         绑定的技能名称列表
 * @param memoryEnabled      是否启用三级记忆（长期记忆 + 滚动摘要）
 * @param webSearchEnabled   是否默认开启联网搜索
 * @param openingStatement   开场白文案
 * @param suggestedQuestions 推荐开场问题列表
 */
public record AgentAppRuntimeConfig(
        UUID appId,
        String appCode,
        String appName,
        UUID versionId,
        int versionNo,
        AgentMode mode,
        UUID modelDefinitionId,
        String systemPrompt,
        List<UUID> kbIds,
        List<String> skillNames,
        boolean memoryEnabled,
        boolean webSearchEnabled,
        String openingStatement,
        List<String> suggestedQuestions
) {
}
