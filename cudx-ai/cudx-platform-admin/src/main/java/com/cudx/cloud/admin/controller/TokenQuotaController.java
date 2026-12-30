package com.cudx.cloud.admin.controller;

import com.cudx.cloud.admin.entity.AiTokenQuotaPolicyEntity;
import com.cudx.cloud.admin.entity.AiTokenUsageLedgerEntity;
import com.cudx.cloud.admin.service.TokenQuotaService;
import com.cudx.cloud.api.admin.enums.AiUsageScene;
import com.cudx.cloud.api.admin.enums.QuotaScopeType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.enums.QuotaPeriodType;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

/**
 * AI Token 配额管理、用量看板与消耗流水外部 REST 控制器。
 */
@RestController
@RequestMapping("/quotas")
public class TokenQuotaController {

    private final TokenQuotaService quotaService;

    /**
     * 构造方法，注入 Token 配额与计量服务。
     */
    public TokenQuotaController(TokenQuotaService quotaService) {
        this.quotaService = quotaService;
    }

    /**
     * 查询当前登录用户生效的个人对话额度与当日/当月已用量（任意已认证用户可访问）。
     */
    @GetMapping("/my")
    public R<TokenQuotaService.MyQuotaOverview> myQuota() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            // 未登录或会话已失效
            throw BusinessException.of(PlatformAdminErrorCode.SESSION_INVALID);
        }
        return R.ok(quotaService.getMyQuota(
                ctx.tenantId(),
                ctx.userId(),
                ctx.activeOrgUuid(),
                ctx.roles() != null ? new ArrayList<>(ctx.roles()) : java.util.List.of()
        ));
    }

    /**
     * 配额规则查询参数。
     */
    public record PolicyQueryParam(
            QuotaScopeType scopeType,
            String keyword,
            String status,
            Integer pageNum,
            Integer pageSize
    ) {}

    /**
     * 周期账本查询参数。
     */
    public record LedgerQueryParam(
            AiUsageScene usageScene,
            String periodType,
            String periodKey,
            String keyword,
            Integer pageNum,
            Integer pageSize
    ) {}

    /**
     * 消耗流水查询参数。
     */
    public record LogQueryParam(
            AiUsageScene usageScene,
            UUID costOrgId,
            String username,
            String modelName,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime startTime,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime endTime,
            Integer pageNum,
            Integer pageSize
    ) {}

    /**
     * 分页查询 Token 配额规则列表。
     */
    @RequirePermission("ai:quota:read")
    @GetMapping("/policies")
    public R<PageResult<AiTokenQuotaPolicyEntity>> pagePolicies(@ModelAttribute PolicyQueryParam param) {
        int pageNum = param.pageNum() != null ? param.pageNum() : 1;
        int pageSize = param.pageSize() != null ? param.pageSize() : 20;
        return R.ok(quotaService.pagePolicies(
                resolveTenantId(),
                new TokenQuotaService.QuotaPolicyQuery(
                        param.scopeType(), param.keyword(), param.status(), pageNum, pageSize)
        ));
    }

    /**
     * 新增 Token 配额规则。
     */
    @RequirePermission("ai:quota:manage")
    @PostMapping("/policies")
    public R<AiTokenQuotaPolicyEntity> createPolicy(@RequestBody TokenQuotaService.QuotaPolicySaveRequest req) {
        UserContext ctx = UserContextHolder.get();
        String operator = ctx != null && ctx.username() != null ? ctx.username() : "system";
        return R.ok(quotaService.createPolicy(resolveTenantId(), operator, req));
    }

    /**
     * 编辑既有 Token 配额规则。
     */
    @RequirePermission("ai:quota:manage")
    @PutMapping("/policies/{id}")
    public R<AiTokenQuotaPolicyEntity> updatePolicy(
            @PathVariable UUID id,
            @RequestBody TokenQuotaService.QuotaPolicySaveRequest req
    ) {
        return R.ok(quotaService.updatePolicy(resolveTenantId(), id, req));
    }

    /**
     * 切换配额规则启停状态。
     */
    @RequirePermission("ai:quota:manage")
    @PutMapping("/policies/{id}/status")
    public R<Void> toggleStatus(@PathVariable UUID id, @RequestBody Map<String, String> body) {
        quotaService.togglePolicyStatus(
                resolveTenantId(), id, body != null ? body.get("status") : EnableStatus.ACTIVE.name());
        return R.ok();
    }

    /**
     * 删除配额规则。
     */
    @RequirePermission("ai:quota:manage")
    @DeleteMapping("/policies/{id}")
    public R<Void> deletePolicy(@PathVariable UUID id) {
        quotaService.deletePolicy(resolveTenantId(), id);
        return R.ok();
    }

    /**
     * 分页查询日/月周期用量汇总账本。
     */
    @RequirePermission("ai:quota:read")
    @GetMapping("/ledger")
    public R<PageResult<AiTokenUsageLedgerEntity>> pageLedger(@ModelAttribute LedgerQueryParam param) {
        int pageNum = param.pageNum() != null ? param.pageNum() : 1;
        int pageSize = param.pageSize() != null ? param.pageSize() : 20;
        String periodType = param.periodType() != null && !param.periodType().isBlank()
                ? param.periodType() : QuotaPeriodType.DAILY.name();
        return R.ok(quotaService.pageLedger(
                resolveTenantId(),
                new TokenQuotaService.UsageLedgerQuery(
                        param.usageScene(), periodType, param.periodKey(), param.keyword(), pageNum, pageSize)
        ));
    }

    /**
     * 分页查询逐笔 Token 消耗明细流水（含筛选汇总统计）。
     */
    @RequirePermission("ai:quota:read")
    @GetMapping("/logs")
    public R<TokenQuotaService.UsageLogPageResult> pageLogs(@ModelAttribute LogQueryParam param) {
        int pageNum = param.pageNum() != null ? param.pageNum() : 1;
        int pageSize = param.pageSize() != null ? param.pageSize() : 20;
        return R.ok(quotaService.pageUsageLogs(
                resolveTenantId(),
                new TokenQuotaService.UsageLogQuery(
                        param.usageScene(), param.costOrgId(), param.username(), param.modelName(),
                        param.startTime(), param.endTime(), pageNum, pageSize)
        ));
    }

    /**
     * 解析当前请求所属租户 ID，缺失时回退为默认租户。
     *
     * @return 租户 ID
     */
    private String resolveTenantId() {
        UserContext ctx = UserContextHolder.get();
        return (ctx != null && ctx.tenantId() != null && !ctx.tenantId().isBlank())
                ? ctx.tenantId().trim()
                : TenantConstants.DEFAULT_TENANT;
    }
}
