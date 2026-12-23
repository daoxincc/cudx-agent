package com.cudx.cloud.api.admin.dto;

import com.cudx.cloud.api.admin.enums.AiUsageScene;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * 单次 AI 模型调用真实 Token 消耗上报载荷（用于写入明细流水并累加日/月账本）。
 *
 * @param tenantId          租户标识
 * @param usageScene        消费场景（CHAT / WORKFLOW / SYSTEM）
 * @param costOrgId         成本归属组织 ID（工作流为流程定义配置的 costOrgId，对话为用户激活组织）
 * @param costOrgName       成本归属组织名称
 * @param userId            归属/触发用户 ID
 * @param username          归属/触发用户名
 * @param bizType           业务来源类型（CHAT_SESSION / WORKFLOW_INSTANCE 等）
 * @param bizId             业务关联 ID（sessionId / instanceId）
 * @param bizName           业务名称摘要（会话标题 / 流程名）
 * @param runId             单次运行 ID
 * @param traceId           链路追踪 ID
 * @param modelDefinitionId 模型定义 ID
 * @param modelName         模型名称
 * @param providerType      供应商协议类型
 * @param promptTokens      本次输入 Token
 * @param completionTokens  本次输出 Token
 * @param cachedTokens      本次缓存命中 Token
 * @param totalTokens       本次计费总 Token（promptTokens + completionTokens）
 * @param estimatedCost     本次预估费用
 * @param latencyMs         调用耗时（毫秒）
 */
public record TokenUsageRecordRequest(
        String tenantId,
        AiUsageScene usageScene,
        UUID costOrgId,
        String costOrgName,
        String userId,
        String username,
        String bizType,
        String bizId,
        String bizName,
        String runId,
        String traceId,
        UUID modelDefinitionId,
        String modelName,
        String providerType,
        long promptTokens,
        long completionTokens,
        long cachedTokens,
        long totalTokens,
        BigDecimal estimatedCost,
        long latencyMs
) {}
