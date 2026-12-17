package com.cudx.cloud.api.audit.dto;

import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Agent 专属审计事件上报载荷（覆盖全链路追踪、工具/MCP调用、LLM成本、HITL审批、多Agent协作、安全护栏）。
 *
 * @param tenantId        租户标识
 * @param sessionId       会话 ID
 * @param turnId          对话轮次 ID
 * @param stepId          步骤 ID
 * @param stepType        步骤类型（USER_INPUT / LLM_CALL / TOOL_CALL / MCP_CALL 等）
 * @param traceId         链路追踪 ID
 * @param actorId         操作人 ID
 * @param actorName       操作人名称
 * @param agentName       当前执行 Agent 名称
 * @param sourceAgent     来源 Agent 名称
 * @param targetAgent     目标 Agent 名称
 * @param handoffSummary  多 Agent 交接摘要
 * @param handoffStatus   多 Agent 交接状态
 * @param toolName        工具名称
 * @param toolArgs        工具调用参数
 * @param toolResult      工具调用结果摘要
 * @param riskLevel       风险等级（LOW / MEDIUM / HIGH / CRITICAL）
 * @param modelName       模型标识
 * @param promptVersion   提示词版本
 * @param modelParams     模型推理参数
 * @param inputTokens     输入 Token 数
 * @param outputTokens    输出 Token 数
 * @param totalTokens     总 Token 数
 * @param estimatedCost   预估费用
 * @param latencyMs       耗时（毫秒）
 * @param status          执行状态
 * @param errorMessage    错误信息
 * @param approvalStatus  审批状态
 * @param approverId      审批人 ID
 * @param approverName    审批人名称
 * @param approvalComment 审批意见
 * @param guardrailType   护栏类型
 * @param blocked         是否触发阻断
 * @param guardrailDetail 护栏命中详情
 * @param inputSummary    输入摘要
 * @param outputSummary   输出摘要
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
        AuditRiskLevel riskLevel,
        String modelName,
        String promptVersion,
        Map<String, Object> modelParams,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        BigDecimal estimatedCost,
        Long latencyMs,
        AuditStatus status,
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
) {
}
