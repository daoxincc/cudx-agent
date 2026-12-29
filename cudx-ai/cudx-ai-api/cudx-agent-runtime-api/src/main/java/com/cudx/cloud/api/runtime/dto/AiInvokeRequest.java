package com.cudx.cloud.api.runtime.dto;

import com.cudx.cloud.api.runtime.enums.AiInvokeMode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 统一无状态 AI 能力调用请求 DTO，供工作流引擎及外围业务微服务（{@code cudx-biz}）复用。
 *
 * @param mode              调用模式（PROMPT / AGENT_APP / SKILL / DIRECT）
 * @param tenantId          租户标识
 * @param callerModule      调用来源模块标识（如 WORKFLOW / ORDER / TICKET）
 * @param callerRefId       关联业务单据或流程实例 ID（用于审计追溯）
 * @param agentAppId        Agent 应用 ID（{@code AGENT_APP} 模式使用）
 * @param agentAppCode      Agent 应用编码（{@code AGENT_APP} 模式备选，{@code agentAppId} 优先）
 * @param promptCode        Prompt 模板编码（{@code PROMPT} 模式使用）
 * @param promptVersionId   指定 Prompt 不可变版本 ID（{@code PROMPT} 模式优先于 {@code promptCode}）
 * @param skillName         技能名称（{@code SKILL} 模式使用）
 * @param systemPrompt      自定义或补充系统提示词
 * @param userPrompt        用户输入正文（或追加补充信息）
 * @param variables         模板占位符变量键值映射
 * @param modelDefinitionId 指定对话模型 ID（留空时继承应用或租户默认模型）
 * @param kbIds             附加检索的知识库 ID 列表（可为空）
 * @param toolCodes         附加允许调用的外部业务接口编码列表（可为空）
 * @param enableTools       是否允许大模型自动调用工具（默认 {@code true}）
 * @param outputJson        是否要求并自动提取结构化 JSON 结果写入 {@code structuredData}
 * @param costOrgId         成本归属组织 ID（工作流场景由流程定义配置透传，可为空）
 * @param costOrgName       成本归属组织名称（可为空）
 * @param bizName           业务来源名称摘要（如流程名称与节点名，用于 Token 流水统计）
 * @param actorUserId       业务触发人 ID（如流程发起人 ID，避免误记到审批人名下）
 * @param actorUsername     业务触发人用户名（可为空）
 * @param releaseBundleId   冻结的候选发布包 ID（Wave 1 G3）
 * @param agentAppVersionId 冻结的 Agent 不可变历史版本 ID（Wave 1 G3）
 * @param modelSnapshotId   冻结的不可变模型配置快照 ID（Wave 1 G3）
 */
public record AiInvokeRequest(
        AiInvokeMode mode,
        String tenantId,
        String callerModule,
        String callerRefId,
        UUID agentAppId,
        String agentAppCode,
        String promptCode,
        UUID promptVersionId,
        String skillName,
        String systemPrompt,
        String userPrompt,
        Map<String, Object> variables,
        UUID modelDefinitionId,
        List<UUID> kbIds,
        List<String> toolCodes,
        Boolean enableTools,
        Boolean outputJson,
        UUID costOrgId,
        String costOrgName,
        String bizName,
        String actorUserId,
        String actorUsername,
        UUID releaseBundleId,
        UUID agentAppVersionId,
        UUID modelSnapshotId
) {
    /**
     * 向后兼容 22 参构造器（未指定发布包冻结版本与模型快照时置空）。
     */
    public AiInvokeRequest(
            AiInvokeMode mode,
            String tenantId,
            String callerModule,
            String callerRefId,
            UUID agentAppId,
            String agentAppCode,
            String promptCode,
            UUID promptVersionId,
            String skillName,
            String systemPrompt,
            String userPrompt,
            Map<String, Object> variables,
            UUID modelDefinitionId,
            List<UUID> kbIds,
            List<String> toolCodes,
            Boolean enableTools,
            Boolean outputJson,
            UUID costOrgId,
            String costOrgName,
            String bizName,
            String actorUserId,
            String actorUsername
    ) {
        this(mode, tenantId, callerModule, callerRefId, agentAppId, agentAppCode,
                promptCode, promptVersionId, skillName, systemPrompt, userPrompt, variables,
                modelDefinitionId, kbIds, toolCodes, enableTools, outputJson,
                costOrgId, costOrgName, bizName, actorUserId, actorUsername,
                null, null, null);
    }

    /**
     * 向后兼容 17 参构造器（未指定成本归属与业务摘要时置空）。
     */
    public AiInvokeRequest(
            AiInvokeMode mode,
            String tenantId,
            String callerModule,
            String callerRefId,
            UUID agentAppId,
            String agentAppCode,
            String promptCode,
            UUID promptVersionId,
            String skillName,
            String systemPrompt,
            String userPrompt,
            Map<String, Object> variables,
            UUID modelDefinitionId,
            List<UUID> kbIds,
            List<String> toolCodes,
            Boolean enableTools,
            Boolean outputJson
    ) {
        this(mode, tenantId, callerModule, callerRefId, agentAppId, agentAppCode,
                promptCode, promptVersionId, skillName, systemPrompt, userPrompt, variables,
                modelDefinitionId, kbIds, toolCodes, enableTools, outputJson,
                null, null, null, null, null, null, null, null);
    }
}
