package com.cudx.cloud.admin.controller.internal;

import com.cudx.cloud.admin.service.TokenQuotaService;
import com.cudx.cloud.api.admin.dto.EffectiveTokenQuota;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 仅供内网微服务（{@code cudx-agent-runtime}）调用的 Token 配额解析与流水落库内部控制器。
 */
@RestController
@RequestMapping("/quotas/internal")
public class TokenQuotaInternalController {

    private final TokenQuotaService quotaService;

    /**
     * 构造方法，注入 Token 配额服务。
     */
    public TokenQuotaInternalController(TokenQuotaService quotaService) {
        this.quotaService = quotaService;
    }

    /**
     * 解析指定用户在个人对话场景下生效的配额策略与当日/当月已用量。
     */
    @GetMapping("/effective/chat")
    public R<EffectiveTokenQuota> resolveEffectiveChatQuota(
            @RequestParam("tenantId") String tenantId,
            @RequestParam("userId") String userId,
            @RequestParam(value = "orgId", required = false) UUID orgId,
            @RequestParam(value = "roles", required = false) String roles
    ) {
        List<String> roleList = (roles == null || roles.isBlank())
                ? List.of()
                : Arrays.stream(roles.split(",")).map(String::trim).filter(s -> !s.isBlank()).toList();
        return R.ok(quotaService.resolveEffectiveChatQuota(tenantId, userId, orgId, roleList));
    }

    /**
     * 解析工作流 AI 节点在成本归属组织下生效的业务池配额策略与当日/当月已用量。
     */
    @GetMapping("/effective/workflow")
    public R<EffectiveTokenQuota> resolveEffectiveWorkflowQuota(
            @RequestParam("tenantId") String tenantId,
            @RequestParam(value = "costOrgId", required = false) UUID costOrgId
    ) {
        return R.ok(quotaService.resolveEffectiveWorkflowQuota(tenantId, costOrgId));
    }

    /**
     * 记录单次真实 Token 消耗明细流水并原子累加日/月账本。
     */
    @PostMapping("/usage")
    public R<Void> recordUsage(@RequestBody TokenUsageRecordRequest request) {
        quotaService.recordUsage(request);
        return R.ok();
    }
}
