package com.cudx.cloud.api.runtime.dto;

import com.cudx.cloud.api.retrieval.dto.CitationItem;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 统一无状态 AI 能力调用响应 DTO。
 *
 * @param runId                     本次执行追踪 ID（与审计日志关联）
 * @param modelName                 实际执行的模型标识
 * @param providerType              模型提供方协议类型
 * @param promptVersion             实际使用的 Prompt 版本标识（如 {@code code:v2}，未引用模板时为空）
 * @param content                   模型生成的文本正文
 * @param structuredData            当开启 {@code outputJson} 时自动提取的 JSON 结构化字段映射
 * @param citations                 本次检索命中的知识库或网页引用来源
 * @param toolCalls                 本次推理期间执行的工具调用记录
 * @param promptTokens              输入 Token 数
 * @param completionTokens          输出 Token 数
 * @param cachedTokens              缓存命中 Token 数
 * @param totalTokens               总 Token 数
 * @param estimatedCost             按模型单价核算的预估费用
 * @param durationMs                端到端耗时（毫秒）
 * @param resolvedAgentAppId        运行时实际解析并执行的 Agent 应用 ID（可选）
 * @param resolvedAgentAppCode      运行时实际解析并执行的 Agent 应用编码（可选）
 * @param resolvedAgentAppVersionId 运行时实际解析并执行的 Agent 版本 ID（可选）
 */
public record AiInvokeResponse(
        String runId,
        String modelName,
        String providerType,
        String promptVersion,
        String content,
        Map<String, Object> structuredData,
        List<CitationItem> citations,
        List<AiToolCallRecord> toolCalls,
        long promptTokens,
        long completionTokens,
        long cachedTokens,
        long totalTokens,
        BigDecimal estimatedCost,
        long durationMs,
        UUID resolvedAgentAppId,
        String resolvedAgentAppCode,
        UUID resolvedAgentAppVersionId
) {
    /** 兼容历史 14 参构造器。 */
    public AiInvokeResponse(
            String runId,
            String modelName,
            String providerType,
            String promptVersion,
            String content,
            Map<String, Object> structuredData,
            List<CitationItem> citations,
            List<AiToolCallRecord> toolCalls,
            long promptTokens,
            long completionTokens,
            long cachedTokens,
            long totalTokens,
            BigDecimal estimatedCost,
            long durationMs
    ) {
        this(runId, modelName, providerType, promptVersion, content, structuredData, citations, toolCalls,
                promptTokens, completionTokens, cachedTokens, totalTokens, estimatedCost, durationMs,
                null, null, null);
    }

    /**
     * 规范化紧凑构造，保证文本、集合和费用不为 null。
     */
    public AiInvokeResponse {
        content = content != null ? content : "";
        structuredData = structuredData != null ? Map.copyOf(structuredData) : Map.of();
        citations = citations != null ? List.copyOf(citations) : List.of();
        toolCalls = toolCalls != null ? List.copyOf(toolCalls) : List.of();
        estimatedCost = estimatedCost != null ? estimatedCost : BigDecimal.ZERO;
    }
}
