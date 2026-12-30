package com.cudx.cloud.integration.controller;

import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.integration.dto.IntegrationLogQuery;
import com.cudx.cloud.integration.entity.IntInvokeLogEntity;
import com.cudx.cloud.integration.service.IntegrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 外部接口出站调用审计日志控制器。
 */
@Tag(name = "外部接口调用日志")
@RestController
@RequestMapping("/integration/logs")
public class IntegrationLogController {

    private final IntegrationService integrationService;

    public IntegrationLogController(IntegrationService integrationService) {
        this.integrationService = integrationService;
    }

    @Operation(summary = "分页查询外部接口调用日志")
    @GetMapping
    @RequirePermission("menu:system:integration-logs")
    public R<PageResult<IntInvokeLogEntity>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String protocol,
            @RequestParam(required = false) String callerModule,
            @RequestParam(required = false) Boolean success,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize
    ) {
        IntegrationLogQuery query = new IntegrationLogQuery(keyword, protocol, callerModule, success, pageNum, pageSize);
        return R.ok(integrationService.pageLogs(requireUser(), query));
    }

    @Operation(summary = "按原参数重放调用记录")
    @PostMapping("/{id}/retry")
    @RequirePermission("integration:log:retry")
    public R<IntegrationInvokeResponse> retry(@PathVariable UUID id) {
        return R.ok(integrationService.retryLog(requireUser(), id));
    }

    /**
     * 获取当前登录用户上下文，缺失时抛出认证异常。
     *
     * @return 当前用户上下文
     */
    private UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null) {
            // 未获取到登录上下文
            throw BusinessException.of(IntegrationErrorCode.LOGIN_CONTEXT_MISSING);
        }
        return user;
    }
}
