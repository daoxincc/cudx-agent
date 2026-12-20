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
        Boolean outputJson
) {}
