package com.cudx.cloud.admin.controller;

import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 资产角色授权管理 REST 控制器。
 */
@Tag(name = "资产授权管理", description = "Agent 应用与 AI 资产的角色可见性白名单授权")
@RestController
@RequestMapping("/grants")
public class AssetGrantController {

    private final AgentAppService agentAppService;

    /**
     * 构造资产角色授权管理控制器。
     *
     * @param agentAppService Agent 应用与资产授权业务服务
     */
    public AssetGrantController(AgentAppService agentAppService) {
        this.agentAppService = agentAppService;
    }

    /** 更新资产角色授权请求体 */
    public record UpdateGrantsRequest(List<String> roleCodes) {}

    /** 查询指定资产已授权的角色列表 */
    @Operation(summary = "查询资产已授权角色")
    @GetMapping("/{assetType}/{assetId}")
    public R<List<String>> listAssetGrants(@PathVariable("assetType") String assetType,
                                           @PathVariable("assetId") String assetId) {
        return R.ok(agentAppService.listAssetGrantRoles(assetType, assetId));
    }

    /** 更新指定资产的角色授权白名单 */
    @Operation(summary = "更新资产角色授权")
    @RequirePermission("agent:manage")
    @PutMapping("/{assetType}/{assetId}")
    public R<Void> updateAssetGrants(@PathVariable("assetType") String assetType,
                                     @PathVariable("assetId") String assetId,
                                     @RequestBody UpdateGrantsRequest req) {
        agentAppService.updateAssetGrants(assetType, assetId, req != null ? req.roleCodes() : List.of());
        return R.ok();
    }
}
