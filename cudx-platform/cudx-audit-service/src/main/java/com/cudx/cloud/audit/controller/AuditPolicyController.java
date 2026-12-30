package com.cudx.cloud.audit.controller;

import com.cudx.cloud.audit.service.AuditPolicyService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计告警规则与热数据保留策略管理控制器。
 */
@Tag(name = "审计治理策略")
@RestController
@RequestMapping("/audit/policy")
public class AuditPolicyController {

    private final AuditPolicyService policyService;

    /**
     * 构造审计策略控制器。
     *
     * @param policyService 审计策略服务
     */
    public AuditPolicyController(AuditPolicyService policyService) {
        this.policyService = policyService;
    }

    /**
     * 查询当前租户生效的审计告警规则阈值与热数据保留天数。
     *
     * @return 审计策略快照
     */
    @Operation(summary = "查询审计告警与保留策略")
    @RequirePermission("menu:audit:overview")
    @GetMapping
    public R<AuditPolicyService.PolicySnapshot> getPolicy() {
        return R.ok(policyService.getEffectivePolicy(currentTenantId()));
    }

    /**
     * 更新当前租户的审计告警规则阈值与热数据保留天数（保存即生效）。
     *
     * @param request 策略更新请求体
     * @return 更新后的策略快照
     */
    @Operation(summary = "更新审计告警与保留策略")
    @RequirePermission("audit:alert:handle")
    @PutMapping
    public R<AuditPolicyService.PolicySnapshot> updatePolicy(@RequestBody AuditPolicyService.UpdatePolicyCommand request) {
        UserContext ctx = UserContextHolder.get();
        String operator = (ctx != null && ctx.username() != null && !ctx.username().isBlank())
                ? ctx.username() : BuiltInRoleConstants.USERNAME_ADMIN;
        return R.ok(policyService.savePolicy(currentTenantId(), request, operator));
    }

    /**
     * 获取当前请求上下文中的租户标识，缺失时回退至默认租户。
     *
     * @return 当前租户标识
     */
    private static String currentTenantId() {
        UserContext ctx = UserContextHolder.get();
        return (ctx != null && ctx.tenantId() != null && !ctx.tenantId().isBlank())
                ? ctx.tenantId() : TenantConstants.DEFAULT_TENANT;
    }
}
