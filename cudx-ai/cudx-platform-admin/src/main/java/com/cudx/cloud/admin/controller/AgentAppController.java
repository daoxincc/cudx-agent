package com.cudx.cloud.admin.controller;

import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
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
 * 企业级 Agent 应用管理与角色资产授权 REST 控制器。
 */
@Tag(name = "Agent 应用管理", description = "多 Agent 应用定义、草稿调试、版本发布与角色可见性授权")
@RestController
@RequestMapping("/api/v1")
public class AgentAppController {

    private final AgentAppService agentAppService;

    /**
     * 构造 Agent 应用管理控制器。
     *
     * @param agentAppService Agent 应用治理业务服务
     */
    public AgentAppController(AgentAppService agentAppService) {
        this.agentAppService = agentAppService;
    }

    /** 新建或编辑 Agent 应用请求体 */
    public record SaveAppRequest(
            String appCode,
            String name,
            String icon,
            String description,
            String mode,
            String visibility,
            String status
    ) {}

    /** 保存 Agent 草稿配置请求体 */
    public record SaveDraftRequest(
            UUID modelDefinitionId,
            UUID promptVersionId,
            String systemPromptOverride,
            List<UUID> kbIds,
            List<String> skillNames,
            List<String> toolCodes,
            List<String> mcpServerIds,
            Boolean memoryEnabled,
            Boolean webSearchEnabled,
            String openingStatement,
            List<String> suggestedQuestions
    ) {}

    /** 更新资产角色授权请求体 */
    public record UpdateGrantsRequest(List<String> roleCodes) {}

    /** 查询 Agent 应用管理列表 */
    @Operation(summary = "查询 Agent 应用列表")
    @GetMapping("/agents")
    public R<List<Map<String, Object>>> listApps(@RequestParam(value = "keyword", required = false) String keyword) {
        return R.ok(agentAppService.listApps(keyword));
    }

    /** 查询当前用户在工作台可用的已发布 Agent 应用列表 */
    @Operation(summary = "查询工作台可用 Agent 应用")
    @GetMapping("/agents/workspace")
    public R<List<Map<String, Object>>> listWorkspaceApps() {
        return R.ok(agentAppService.listWorkspaceApps());
    }

    /** 查询指定 Agent 应用详情（含草稿、版本历史与授权角色） */
    @Operation(summary = "查询 Agent 应用详情")
    @GetMapping("/agents/{id}")
    public R<Map<String, Object>> getAppDetail(@PathVariable("id") UUID id) {
        return R.ok(agentAppService.getAppDetail(id));
    }

    /** 新建 Agent 应用 */
    @Operation(summary = "新建 Agent 应用")
    @RequirePermission("agent:manage")
    @PostMapping("/agents")
    public R<Map<String, Object>> createApp(@RequestBody SaveAppRequest req) {
        UUID id = agentAppService.createApp(new AgentAppService.SaveAppCommand(
                req.appCode(), req.name(), req.icon(), req.description(), req.mode(), req.visibility(), req.status()));
        return R.ok(Map.of("id", id));
    }

    /** 编辑 Agent 应用基础信息 */
    @Operation(summary = "编辑 Agent 应用基础信息")
    @RequirePermission("agent:manage")
    @PutMapping("/agents/{id}")
    public R<Void> updateAppMeta(@PathVariable("id") UUID id, @RequestBody SaveAppRequest req) {
        agentAppService.updateAppMeta(id, new AgentAppService.SaveAppCommand(
                req.appCode(), req.name(), req.icon(), req.description(), req.mode(), req.visibility(), req.status()));
        return R.ok();
    }

    /** 保存 Agent 应用草稿配置 */
    @Operation(summary = "保存 Agent 应用草稿配置")
    @RequirePermission("agent:manage")
    @PutMapping("/agents/{id}/draft")
    public R<Void> saveDraft(@PathVariable("id") UUID id, @RequestBody SaveDraftRequest req) {
        agentAppService.saveDraft(id, new AgentAppService.SaveDraftCommand(
                req.modelDefinitionId(),
                req.promptVersionId(),
                req.systemPromptOverride(),
                req.kbIds(),
                req.skillNames(),
                req.toolCodes(),
                req.mcpServerIds(),
                !Boolean.FALSE.equals(req.memoryEnabled()),
                Boolean.TRUE.equals(req.webSearchEnabled()),
                req.openingStatement(),
                req.suggestedQuestions()
        ));
        return R.ok();
    }

    /** 发布 Agent 应用新版本 */
    @Operation(summary = "发布 Agent 应用新版本")
    @RequirePermission("agent:manage")
    @PostMapping("/agents/{id}/publish")
    public R<Map<String, Object>> publishApp(@PathVariable("id") UUID id) {
        return R.ok(agentAppService.publishApp(id));
    }

    /** 删除 Agent 应用 */
    @Operation(summary = "删除 Agent 应用")
    @RequirePermission("agent:manage")
    @DeleteMapping("/agents/{id}")
    public R<Void> deleteApp(@PathVariable("id") UUID id) {
        agentAppService.deleteApp(id);
        return R.ok();
    }

    /** 查询指定资产已授权的角色列表 */
    @Operation(summary = "查询资产已授权角色")
    @GetMapping("/grants/{assetType}/{assetId}")
    public R<List<String>> listAssetGrants(@PathVariable("assetType") String assetType,
                                           @PathVariable("assetId") String assetId) {
        return R.ok(agentAppService.listAssetGrantRoles(assetType, assetId));
    }

    /** 更新指定资产的角色授权白名单 */
    @Operation(summary = "更新资产角色授权")
    @RequirePermission("agent:manage")
    @PutMapping("/grants/{assetType}/{assetId}")
    public R<Void> updateAssetGrants(@PathVariable("assetType") String assetType,
                                     @PathVariable("assetId") String assetId,
                                     @RequestBody UpdateGrantsRequest req) {
        agentAppService.updateAssetGrants(assetType, assetId, req != null ? req.roleCodes() : List.of());
        return R.ok();
    }
}
