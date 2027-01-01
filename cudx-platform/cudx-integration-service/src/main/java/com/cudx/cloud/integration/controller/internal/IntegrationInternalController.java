package com.cudx.cloud.integration.controller.internal;

import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.integration.service.IntegrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 外部接口集成中心内部微服务调用控制器（网关已屏蔽外部直连）。
 */
@Tag(name = "外部接口内部代理")
@RestController
@RequestMapping("/integration/internal")
public class IntegrationInternalController {

    private final IntegrationService integrationService;

    public IntegrationInternalController(IntegrationService integrationService) {
        this.integrationService = integrationService;
    }

    @Operation(summary = "内部微服务代理调用外部接口")
    @PostMapping("/invoke")
    public R<IntegrationInvokeResponse> invoke(@RequestBody IntegrationInvokeRequest request) {
        UserContext ctx = UserContextHolder.get();
        String operator = "internal-service";
        if (ctx != null && ctx.isAuthenticated()) {
            if (request != null) {
                String tenant = resolveTenant(ctx, request.tenantId());
                request = new IntegrationInvokeRequest(tenant, request.endpointCode(), request.callerModule(),
                        request.callerRefId(), request.params(), request.extraHeaders());
            }
            operator = (ctx.username() != null && !ctx.username().isBlank()) ? ctx.username() : ctx.userId();
        }
        return R.ok(integrationService.invoke(request, operator));
    }

    @Operation(summary = "查询指定租户启用中的外部接口摘要列表")
    @GetMapping("/endpoints")
    public R<List<IntegrationEndpointSummary>> listEnabledEndpoints(
            @RequestParam(required = false) String tenantId) {
        return R.ok(integrationService.listEnabledEndpoints(resolveTenant(UserContextHolder.get(), tenantId)));
    }

    /**
     * 有登录用户时继承其租户并校验显式参数，后台服务继续使用请求指定的租户。
     *
     * @param ctx 当前用户上下文
     * @param requested 请求中的租户编号
     * @return 本次调用的有效租户
     */
    private String resolveTenant(UserContext ctx, String requested) {
        String tenant = requested == null || requested.isBlank() ? null : requested.trim();
        if (ctx == null || !ctx.isAuthenticated()) {
            return tenant == null ? TenantConstants.DEFAULT_TENANT : tenant;
        }
        String current = ctx.tenantId();
        if (current == null || current.isBlank() || (tenant != null && !tenant.equals(current.trim()))) {
            // 内部代理调用租户上下文不一致
            throw BusinessException.of(IntegrationErrorCode.INTERNAL_TENANT_MISMATCH);
        }
        return current.trim();
    }
}
