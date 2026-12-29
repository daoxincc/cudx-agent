package com.cudx.cloud.api.workflow.ai;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流侧调用 AI 执行能力的最小响应契约 DTO。
 *
 * @param runId                     本次执行追踪 ID
 * @param modelName                 实际执行模型标识
 * @param promptVersion             实际使用 Prompt 版本标识
 * @param content                   模型生成文本正文
 * @param structuredData            结构化 JSON 字段映射
 * @param citations                 检索来源引用列表
 * @param toolCalls                 工具调用摘要列表
 * @param promptTokens              输入 Token 数
 * @param completionTokens          输出 Token 数
 * @param cachedTokens              缓存命中 Token 数
 * @param totalTokens               总 Token 数
 * @param estimatedCost             预估费用
 * @param resolvedAgentAppId        运行时实际解析并执行的 Agent 应用 ID（可选）
 * @param resolvedAgentAppCode      运行时实际解析并执行的 Agent 应用编码（可选）
 * @param resolvedAgentAppVersionId 运行时实际解析并执行的 Agent 版本 ID（可选）
 */
public record WorkflowAiInvokeResponse(
        String runId,
        String modelName,
        String promptVersion,
        String content,
        Map<String, Object> structuredData,
        List<WorkflowAiCitation> citations,
        List<WorkflowAiToolCall> toolCalls,
        long promptTokens,
        long completionTokens,
        long cachedTokens,
        long totalTokens,
        BigDecimal estimatedCost,
        UUID resolvedAgentAppId,
        String resolvedAgentAppCode,
        UUID resolvedAgentAppVersionId
) {
    /** 兼容历史 12 参构造器。 */
    public WorkflowAiInvokeResponse(
            String runId,
            String modelName,
            String promptVersion,
            String content,
            Map<String, Object> structuredData,
            List<WorkflowAiCitation> citations,
            List<WorkflowAiToolCall> toolCalls,
            long promptTokens,
            long completionTokens,
            long cachedTokens,
            long totalTokens,
            BigDecimal estimatedCost
    ) {
        this(runId, modelName, promptVersion, content, structuredData, citations, toolCalls,
                promptTokens, completionTokens, cachedTokens, totalTokens, estimatedCost,
                null, null, null);
    }

    /**
     * 规范化紧凑构造，确保正文、集合与费用不为 {@code null}。
     */
    public WorkflowAiInvokeResponse {
        content = content != null ? content : "";
        structuredData = structuredData != null ? Map.copyOf(structuredData) : Map.of();
        citations = citations != null ? List.copyOf(citations) : List.of();
        toolCalls = toolCalls != null ? List.copyOf(toolCalls) : List.of();
        estimatedCost = estimatedCost != null ? estimatedCost : BigDecimal.ZERO;
    }
}
