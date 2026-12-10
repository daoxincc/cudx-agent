package com.cudx.cloud.common.audit;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Agent 专属审计事件上报载荷（覆盖全链路追踪、工具/MCP调用、LLM成本、HITL审批、多Agent协作、安全护栏）。
 */
public record AgentAuditEventRequest(
        String tenantId,
        String sessionId,
        String turnId,
        String stepId,
        String stepType,
        String traceId,
        String actorId,
        String actorName,
        String agentName,
        String sourceAgent,
        String targetAgent,
        String handoffSummary,
        String handoffStatus,
        String toolName,
        Map<String, Object> toolArgs,
        String toolResult,
        String riskLevel,
        String modelName,
        String promptVersion,
        Map<String, Object> modelParams,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        BigDecimal estimatedCost,
        Long latencyMs,
        String status,
        String errorMessage,
        String approvalStatus,
        String approverId,
        String approverName,
        String approvalComment,
        String guardrailType,
        Boolean blocked,
        String guardrailDetail,
        String inputSummary,
        String outputSummary
) {}
