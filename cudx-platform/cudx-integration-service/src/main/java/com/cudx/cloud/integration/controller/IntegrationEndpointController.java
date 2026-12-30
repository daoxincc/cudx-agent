package com.cudx.cloud.integration.controller;

import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.integration.dto.EndpointDebugRequest;
import com.cudx.cloud.integration.dto.IntegrationEndpointQuery;
import com.cudx.cloud.integration.dto.IntegrationEndpointSaveRequest;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.service.IntegrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 外部接口定义管理与在线调试控制器。
 */
@Tag(name = "外部接口定义管理")
@RestController
@RequestMapping("/integration/endpoints")
public class IntegrationEndpointController {

    private final IntegrationService integrationService;

    public IntegrationEndpointController(IntegrationService integrationService) {
        this.integrationService = integrationService;
    }

    @Operation(summary = "分页查询外部接口定义")
    @GetMapping
    @RequirePermission("menu:system:integration")
    public R<PageResult<IntEndpointEntity>> page(
            @RequestParam(required = false) UUID systemId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String protocol,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize
    ) {
        IntegrationEndpointQuery query = new IntegrationEndpointQuery(systemId, keyword, protocol, pageNum, pageSize);
        return R.ok(integrationService.pageEndpoints(requireUser(), query));
    }

    @Operation(summary = "查询启用中的外部接口摘要（供流程设计器等选择）")
    @GetMapping("/enabled")
    @RequirePermission({
            "menu:system:integration",
            "menu:workflow:definitions",
            "menu:ai:agents",
            "wf:def:manage",
            "agent:app:manage",
            "integration:endpoint:manage"
    })
    public R<List<IntegrationEndpointSummary>> listEnabled() {
        UserContext user = requireUser();
        return R.ok(integrationService.listEnabledEndpoints(user.tenantId()));
    }

    @Operation(summary = "创建外部接口定义")
    @PostMapping
    @RequirePermission("integration:endpoint:manage")
    public R<IntEndpointEntity> create(@RequestBody IntegrationEndpointSaveRequest req) {
        return R.ok(integrationService.createEndpoint(requireUser(), req));
    }

    @Operation(summary = "更新外部接口定义")
    @PutMapping("/{id}")
    @RequirePermission("integration:endpoint:manage")
    public R<IntEndpointEntity> update(@PathVariable UUID id, @RequestBody IntegrationEndpointSaveRequest req) {
        return R.ok(integrationService.updateEndpoint(requireUser(), id, req));
    }

    @Operation(summary = "删除外部接口定义")
    @DeleteMapping("/{id}")
    @RequirePermission("integration:endpoint:manage")
    public R<Void> delete(@PathVariable UUID id) {
        integrationService.deleteEndpoint(requireUser(), id);
        return R.ok();
    }

    @Operation(summary = "在线调试外部接口")
    @PostMapping("/{id}/debug")
    @RequirePermission("integration:endpoint:debug")
    public R<IntegrationInvokeResponse> debug(@PathVariable UUID id, @RequestBody(required = false) EndpointDebugRequest req) {
        return R.ok(integrationService.debugEndpoint(requireUser(), id, req));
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
