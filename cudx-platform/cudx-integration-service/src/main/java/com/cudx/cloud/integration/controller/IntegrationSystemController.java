package com.cudx.cloud.integration.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.integration.dto.IntegrationSystemSaveRequest;
import com.cudx.cloud.integration.dto.IntegrationSystemVO;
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
import java.util.Map;
import java.util.UUID;

/**
 * 外部系统连接器管理控制器。
 */
@Tag(name = "外部系统连接器管理")
@RestController
@RequestMapping("/integration/systems")
public class IntegrationSystemController {

    private final IntegrationService integrationService;

    public IntegrationSystemController(IntegrationService integrationService) {
        this.integrationService = integrationService;
    }

    @Operation(summary = "查询外部系统连接器列表")
    @GetMapping
    @RequirePermission("menu:system:integration")
    public R<List<IntegrationSystemVO>> list(@RequestParam(required = false) String keyword) {
        return R.ok(integrationService.listSystems(requireUser(), keyword));
    }

    @Operation(summary = "创建外部系统连接器")
    @PostMapping
    @RequirePermission("integration:system:manage")
    public R<IntegrationSystemVO> create(@RequestBody IntegrationSystemSaveRequest req) {
        return R.ok(integrationService.createSystem(requireUser(), req));
    }

    @Operation(summary = "更新外部系统连接器")
    @PutMapping("/{id}")
    @RequirePermission("integration:system:manage")
    public R<IntegrationSystemVO> update(@PathVariable UUID id, @RequestBody IntegrationSystemSaveRequest req) {
        return R.ok(integrationService.updateSystem(requireUser(), id, req));
    }

    @Operation(summary = "删除外部系统连接器")
    @DeleteMapping("/{id}")
    @RequirePermission("integration:system:manage")
    public R<Void> delete(@PathVariable UUID id) {
        integrationService.deleteSystem(requireUser(), id);
        return R.ok();
    }

    @Operation(summary = "测试外部系统连接与鉴权")
    @PostMapping("/{id}/test")
    @RequirePermission("integration:system:manage")
    public R<Map<String, Object>> testConnection(@PathVariable UUID id) {
        return R.ok(integrationService.testSystemConnection(requireUser(), id));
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
