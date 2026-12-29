package com.cudx.cloud.api.workflow.ai;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流侧调用 AI 执行能力的最小请求契约 DTO。
 * <p>
 * 字段名与 {@code cudx-agent-runtime} 内部接口 {@code /api/v1/ai/internal/invoke} 保持协议兼容，
 * 由平台域定义、AI 域实现，严格遵守单向依赖红线。
 *
 * @param mode              调用模式
 * @param tenantId          租户标识
 * @param callerModule      调用来源模块标识
 * @param callerRefId       流程实例 ID
 * @param agentAppId        Agent 应用 ID
 * @param agentAppCode      Agent 应用编码
 * @param promptCode        Prompt 模板编码
 * @param promptVersionId   Prompt 不可变版本 ID
 * @param skillName         技能名称
 * @param systemPrompt      自定义系统提示词
 * @param userPrompt        用户输入正文
 * @param variables         已渲染模板变量映射
 * @param modelDefinitionId 指定对话模型 ID
 * @param kbIds             附加检索知识库 ID 列表
 * @param toolCodes         附加允许调用工具编码列表
 * @param enableTools       是否允许自动调用工具
 * @param outputJson        是否要求解析结构化 JSON
 * @param costOrgId         成本归属组织 ID
 * @param bizName           业务来源名称摘要
 * @param actorUserId       业务触发人 ID
 * @param actorUsername     业务触发人用户名
 * @param releaseBundleId   冻结的候选发布包 ID（Wave 1 G3）
 * @param agentAppVersionId 冻结的 Agent 不可变历史版本 ID（Wave 1 G3）
 * @param modelSnapshotId   冻结的不可变模型配置快照 ID（Wave 1 G3）
 */
public record WorkflowAiInvokeRequest(
        WorkflowAiInvokeMode mode,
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
        String bizName,
        String actorUserId,
        String actorUsername,
        UUID releaseBundleId,
        UUID agentAppVersionId,
        UUID modelSnapshotId
) {
    /**
     * 兼容 21 参构造器（未显式携带冻结发布包与快照标识时置空）。
     */
    public WorkflowAiInvokeRequest(
            WorkflowAiInvokeMode mode,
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
            String bizName,
            String actorUserId,
            String actorUsername
    ) {
        this(mode, tenantId, callerModule, callerRefId, agentAppId, agentAppCode,
                promptCode, promptVersionId, skillName, systemPrompt, userPrompt, variables,
                modelDefinitionId, kbIds, toolCodes, enableTools, outputJson,
                costOrgId, bizName, actorUserId, actorUsername, null, null, null);
    }
}
