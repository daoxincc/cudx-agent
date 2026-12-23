package com.cudx.cloud.api.admin.client;

import com.cudx.cloud.api.admin.dto.EffectiveTokenQuota;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.UUID;

/**
 * AI Token 配额与用量计量（{@code cudx-platform-admin}）声明式内部 HTTP 客户端。
 */
@HttpExchange("http://cudx-platform-admin/api/v1/quotas/internal")
public interface TokenQuotaInternalClient {

    /**
     * 解析指定用户在个人对话场景下生效的配额策略与当日/当月已用量。
     *
     * @param tenantId 租户标识
     * @param userId   用户 ID
     * @param orgId    当前激活组织 ID（可为空）
     * @param roles    逗号分隔的角色编码集合（可为空）
     * @return 合并后的有效配额快照
     */
    @GetExchange("/effective/chat")
    R<EffectiveTokenQuota> resolveEffectiveChatQuota(
            @RequestParam("tenantId") String tenantId,
            @RequestParam("userId") String userId,
            @RequestParam(value = "orgId", required = false) UUID orgId,
            @RequestParam(value = "roles", required = false) String roles
    );

    /**
     * 解析指定组织在工作流场景下生效的业务池配额策略与当日/当月已用量。
     *
     * @param tenantId  租户标识
     * @param costOrgId 流程配置的 AI 成本归属组织 ID（可为空）
     * @return 合并后的有效配额快照
     */
    @GetExchange("/effective/workflow")
    R<EffectiveTokenQuota> resolveEffectiveWorkflowQuota(
            @RequestParam("tenantId") String tenantId,
            @RequestParam(value = "costOrgId", required = false) UUID costOrgId
    );

    /**
     * 记录单次真实 Token 消耗明细流水并原子累加日/月账本。
     *
     * @param request Token 消耗记录请求
     * @return 通用成功响应
     */
    @PostExchange("/usage")
    R<Void> recordUsage(@RequestBody TokenUsageRecordRequest request);
}
