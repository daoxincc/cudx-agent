package com.cudx.cloud.runtime.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Agent Trace Explorer 响应 DTO 聚合定义。
 */
public final class AgentTraceDtos {

    /** 私有构造器，禁止外部实例化 DTO 聚合容器类。 */
    private AgentTraceDtos() {
    }

    /**
     * Run 列表摘要项。
     */
    public record TraceRunSummary(
            String runId,
            String traceId,
            String sessionId,
            String sourceScene,
            UUID agentAppId,
            String agentCode,
            String agentVersion,
            String promptVersion,
            String modelName,
            String providerType,
            String userId,
            String username,
            String status,
            String errorMessage,
            boolean hasError,
            boolean hasHitl,
            String inputPreview,
            String outputPreview,
            Long ttftMs,
            long totalDurationMs,
            long promptTokens,
            long completionTokens,
            long cachedTokens,
            long totalTokens,
            BigDecimal estimatedCost,
            int spanCount,
            int toolCallCount,
            int toolErrorCount,
            int ragCallCount,
            int ragHitCount,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt
    ) {}

    /**
     * 层级化 Span 节点（含瀑布时间轴相对偏移量与树形子节点）。
     */
    public record TraceSpanNode(
            String spanId,
            String parentSpanId,
            String spanType,
            String spanName,
            String status,
            int seqNo,
            int depth,
            long offsetMs,
            long durationMs,
            Long ttftMs,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt,
            String modelName,
            String promptVersion,
            long promptTokens,
            long completionTokens,
            long cachedTokens,
            long totalTokens,
            BigDecimal estimatedCost,
            String toolName,
            boolean idempotentHit,
            Integer ragHitCount,
            String errorCode,
            String errorMessage,
            Map<String, Object> inputPayload,
            Map<String, Object> outputPayload,
            Map<String, Object> metadata,
            List<TraceSpanNode> children
    ) {}

    /**
     * 单次 Run 完整详情（含 Run 摘要、扁平按序 Span 列表与树形结构）。
     */
    public record TraceRunDetail(
            TraceRunSummary run,
            List<TraceSpanNode> spans,
            List<TraceSpanNode> spanTree
    ) {}

    /**
     * 运行监控大盘时间序列趋势点。
     */
    public record TraceMetricsTrendPoint(
            String bucketLabel,
            long totalRuns,
            long successRuns,
            long errorRuns,
            double avgTtftMs,
            double avgDurationMs,
            long totalTokens,
            BigDecimal totalCost
    ) {}

    /**
     * 运行监控大盘聚合指标总览。
     */
    public record TraceMetricsOverview(
            int rangeHours,
            String bucketGranularity,
            long totalRuns,
            long successRuns,
            long errorRuns,
            long hitlRuns,
            double taskSuccessRate,
            double modelErrorRate,
            double ttftP50Ms,
            double ttftP95Ms,
            double ttftP99Ms,
            double avgDurationMs,
            double p95DurationMs,
            long totalToolCalls,
            long totalToolErrors,
            double toolSuccessRate,
            long totalRagCalls,
            double ragHitRate,
            long totalPromptTokens,
            long totalCompletionTokens,
            long totalCachedTokens,
            long totalTokens,
            BigDecimal totalCost,
            List<TraceMetricsTrendPoint> trend
    ) {}

    /**
     * 一键转化为 Eval 评测用例的导出结果。
     */
    public record TraceEvalCaseExport(
            String runId,
            String caseTitle,
            String agentCode,
            String modelName,
            String promptVersion,
            String userInput,
            String actualOutput,
            List<String> invokedTools,
            List<Map<String, Object>> toolAssertions,
            List<String> retrievedSources,
            Long baselineDurationMs,
            BigDecimal baselineCost,
            String jsonlLine
    ) {}
}
