package com.cudx.cloud.admin.service;

import com.cudx.cloud.api.admin.dto.EffectiveTokenQuota;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.api.admin.enums.AiUsageScene;
import com.cudx.cloud.api.admin.enums.QuotaExceedAction;
import com.cudx.cloud.api.admin.enums.QuotaScopeType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.admin.entity.AiTokenQuotaPolicyEntity;
import com.cudx.cloud.admin.entity.AiTokenUsageLedgerEntity;
import com.cudx.cloud.admin.entity.AiTokenUsageLogEntity;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * AI Token 配额策略、周期用量账本与消耗流水服务接口。
 */
public interface TokenQuotaService {

    /**
     * 新增或更新配额规则请求。
     */
    record QuotaPolicySaveRequest(
            QuotaScopeType scopeType,
            String targetId,
            String targetName,
            Long dailyTokenLimit,
            Long monthlyTokenLimit,
            QuotaExceedAction exceedAction,
            Integer warnThresholdPct,
            String status,
            String remark
    ) {}

    /**
     * 配额规则分页查询条件。
     */
    record QuotaPolicyQuery(
            QuotaScopeType scopeType,
            String keyword,
            String status,
            int pageNum,
            int pageSize
    ) {}

    /**
     * 周期用量账本分页查询条件。
     */
    record UsageLedgerQuery(
            AiUsageScene usageScene,
            String periodType,
            String periodKey,
            String keyword,
            int pageNum,
            int pageSize
    ) {}

    /**
     * 逐笔 Token 消耗流水分页查询条件。
     */
    record UsageLogQuery(
            AiUsageScene usageScene,
            UUID costOrgId,
            String username,
            String modelName,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            int pageNum,
            int pageSize
    ) {}

    /**
     * 流水查询汇总统计结果。
     */
    record UsageSummaryStats(
            long totalRequests,
            long totalPromptTokens,
            long totalCompletionTokens,
            long totalCachedTokens,
            long totalTokens,
            BigDecimal totalEstimatedCost
    ) {}

    /**
     * 流水分页与汇总聚合结果。
     */
    record UsageLogPageResult(
            PageResult<AiTokenUsageLogEntity> page,
            UsageSummaryStats summary
    ) {}

    /**
     * 当前登录用户的个人额度概览。
     */
    record MyQuotaOverview(
            QuotaScopeType matchedScope,
            long dailyTokenLimit,
            long dailyUsedTokens,
            long monthlyTokenLimit,
            long monthlyUsedTokens,
            QuotaExceedAction exceedAction
    ) {}

    PageResult<AiTokenQuotaPolicyEntity> pagePolicies(String tenantId, QuotaPolicyQuery query);

    AiTokenQuotaPolicyEntity createPolicy(String tenantId, String operator, QuotaPolicySaveRequest req);

    AiTokenQuotaPolicyEntity updatePolicy(String tenantId, UUID id, QuotaPolicySaveRequest req);

    void togglePolicyStatus(String tenantId, UUID id, String status);

    void deletePolicy(String tenantId, UUID id);

    PageResult<AiTokenUsageLedgerEntity> pageLedger(String tenantId, UsageLedgerQuery query);

    UsageLogPageResult pageUsageLogs(String tenantId, UsageLogQuery query);

    MyQuotaOverview getMyQuota(String tenantId, String userId, UUID activeOrgId, List<String> roles);

    EffectiveTokenQuota resolveEffectiveChatQuota(String tenantId, String userId, UUID activeOrgId, List<String> roles);

    EffectiveTokenQuota resolveEffectiveWorkflowQuota(String tenantId, UUID costOrgId);

    void recordUsage(TokenUsageRecordRequest request);
}
