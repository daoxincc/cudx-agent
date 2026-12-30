package com.cudx.cloud.runtime.security;

import com.cudx.cloud.api.admin.client.TokenQuotaInternalClient;
import com.cudx.cloud.api.admin.dto.EffectiveTokenQuota;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.api.admin.enums.QuotaExceedAction;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * AI Token 运行期配额守卫：负责调用前配额预检（Fail-Fast）与调用后异步流水落库/账本累加。
 */
@Slf4j
@Component
public class TokenQuotaGuard {

    private static final int HTTP_TOO_MANY_REQUESTS = 429;

    private final TokenQuotaInternalClient quotaClient;

    /**
     * 构造方法，注入控制面 Token 配额内部客户端。
     *
     * @param quotaClient 控制面 Token 配额内部客户端
     */
    public TokenQuotaGuard(TokenQuotaInternalClient quotaClient) {
        this.quotaClient = quotaClient;
    }

    /**
     * 个人对话前置配额校验：按 USER > ROLE > ORG > TENANT_DEFAULT 规则校验日/月 Token 限额。
     * 管理员同样受配额规则约束（除非显式配置 -1）。
     *
     * @param user 当前登录用户上下文
     */
    public void assertChatQuotaAvailable(UserContext user) {
        if (user == null || !user.isAuthenticated()) {
            return;
        }
        String tenantId = normalizeTenant(user.tenantId());
        String rolesCsv = user.roles() != null ? String.join(",", user.roles()) : "";
        EffectiveTokenQuota quota = fetchChatQuotaSafely(tenantId, user.userId(), user.activeOrgUuid(), rolesCsv);
        evaluateQuota("用户[" + user.username() + "]", quota);
    }

    /**
     * 审批工作流 AI 节点前置配额校验：按流程定义配置的成本归属组织校验独立业务池配额。
     *
     * @param tenantId  租户标识
     * @param costOrgId 成本归属组织 ID（可为空）
     */
    public void assertWorkflowQuotaAvailable(String tenantId, UUID costOrgId) {
        String tid = normalizeTenant(tenantId);
        EffectiveTokenQuota quota = fetchWorkflowQuotaSafely(tid, costOrgId);
        String subject = costOrgId != null ? "工作流成本组织[" + costOrgId + "]" : "工作流默认业务池";
        evaluateQuota(subject, quota);
    }

    /**
     * 异步上报单次真实 Token 消耗明细流水并累加周期账本，不阻塞主链路响应。
     *
     * @param request Token 消耗记录载荷
     */
    public void recordUsageAsync(TokenUsageRecordRequest request) {
        if (request == null) {
            return;
        }
        if (request.totalTokens() <= 0L && request.promptTokens() <= 0L && request.completionTokens() <= 0L) {
            return;
        }
        Thread.startVirtualThread(UserContextHolder.wrap(() -> {
            try {
                quotaClient.recordUsage(request);
            } catch (Exception ex) {
                log.warn("异步上报 Token 用量失败: scene={}, runId={}, reason={}",
                        request.usageScene(), request.runId(), ex.getMessage());
            }
        }));
    }

    /**
     * 评估当前周期用量是否触及日/月上限，按 BLOCK / WARN 策略执行阻断或告警放行。
     */
    void evaluateQuota(String subject, EffectiveTokenQuota quota) {
        if (quota == null) {
            return;
        }
        boolean dailyExceeded = quota.dailyTokenLimit() >= 0L && quota.dailyUsedTokens() >= quota.dailyTokenLimit();
        boolean monthlyExceeded = quota.monthlyTokenLimit() >= 0L && quota.monthlyUsedTokens() >= quota.monthlyTokenLimit();
        if (!dailyExceeded && !monthlyExceeded) {
            return;
        }
        String periodText = dailyExceeded
                ? String.format("今日已用 %d / 上限 %d Token", quota.dailyUsedTokens(), quota.dailyTokenLimit())
                : String.format("本月已用 %d / 上限 %d Token", quota.monthlyUsedTokens(), quota.monthlyTokenLimit());
        if (quota.exceedAction() == QuotaExceedAction.WARN) {
            log.warn("Token 配额已超限（告警放行模式）: subject={}, scope={}, detail={}",
                    subject, quota.matchedScope(), periodText);
            return;
        }
        if (dailyExceeded) {
            // Token 配额已用尽（今日已用 {0} / 上限 {1} Token），请联系管理员调整额度或等待下周期重置
            throw BusinessException.of(
                    RuntimeErrorCode.TOKEN_QUOTA_DAILY_EXCEEDED,
                    quota.dailyUsedTokens(),
                    quota.dailyTokenLimit()
            );
        }
        // Token 配额已用尽（本月已用 {0} / 上限 {1} Token），请联系管理员调整额度或等待下周期重置
        throw BusinessException.of(
                RuntimeErrorCode.TOKEN_QUOTA_MONTHLY_EXCEEDED,
                quota.monthlyUsedTokens(),
                quota.monthlyTokenLimit()
        );
    }

    /**
     * 安全拉取对话场景的有效 Token 配额，远程调用异常时按可用优先策略降级为不限额。
     *
     * @param tenantId 租户 ID
     * @param userId   用户 ID
     * @param orgId    所属组织 ID
     * @param rolesCsv 角色编码列表（逗号分隔）
     * @return 生效的 Token 配额策略
     */
    private EffectiveTokenQuota fetchChatQuotaSafely(String tenantId, String userId, UUID orgId, String rolesCsv) {
        try {
            R<EffectiveTokenQuota> resp = quotaClient.resolveEffectiveChatQuota(tenantId, userId, orgId, rolesCsv);
            return resp != null && resp.data() != null ? resp.data() : EffectiveTokenQuota.unlimited();
        } catch (Exception ex) {
            log.warn("解析对话有效 Token 配额失败，降级放行: userId={}, reason={}",
                    userId, ex.getMessage());
            return EffectiveTokenQuota.unlimited();
        }
    }

    /**
     * 安全拉取工作流场景的有效 Token 配额，远程调用异常时按可用优先策略降级为不限额。
     *
     * @param tenantId  租户 ID
     * @param costOrgId 成本归属组织 ID
     * @return 生效的 Token 配额策略
     */
    private EffectiveTokenQuota fetchWorkflowQuotaSafely(String tenantId, UUID costOrgId) {
        try {
            R<EffectiveTokenQuota> resp = quotaClient.resolveEffectiveWorkflowQuota(tenantId, costOrgId);
            return resp != null && resp.data() != null ? resp.data() : EffectiveTokenQuota.unlimited();
        } catch (Exception ex) {
            log.warn("解析工作流有效 Token 配额失败，降级放行: costOrgId={}, reason={}",
                    costOrgId, ex.getMessage());
            return EffectiveTokenQuota.unlimited();
        }
    }

    /**
     * 规范化租户 ID，空白时回退为默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    private String normalizeTenant(String tenantId) {
        return (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : TenantConstants.DEFAULT_TENANT;
    }
}
