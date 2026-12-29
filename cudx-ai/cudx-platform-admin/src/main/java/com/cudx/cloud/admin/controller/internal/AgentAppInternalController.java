package com.cudx.cloud.admin.controller.internal;

import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.common.api.R;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Agent 应用控制面内部控制器（仅供内网 {@code @HttpExchange} 调用，网关层已阻断外部访问）。
 */
@Hidden
@RestController
@RequestMapping("/agents/internal")
public class AgentAppInternalController {

    private final AgentAppService agentAppService;

    /**
     * 构造 Agent 应用内部控制器。
     *
     * @param agentAppService Agent 应用治理业务服务
     */
    public AgentAppInternalController(AgentAppService agentAppService) {
        this.agentAppService = agentAppService;
    }

    /**
     * 按租户与应用 ID 获取运行期配置快照（支持草稿调试模式）。
     *
     * @param appId    应用 ID
     * @param tenantId 租户标识
     * @param useDraft 是否加载草稿版本
     * @return 运行期 Agent 应用配置
     */
    @GetMapping("/{appId}/runtime")
    public R<AgentAppRuntimeConfig> getRuntimeConfig(@PathVariable("appId") UUID appId,
                                                     @RequestParam("tenantId") String tenantId,
                                                     @RequestParam(value = "useDraft", required = false) Boolean useDraft) {
        return R.ok(agentAppService.resolveRuntimeConfig(appId, tenantId, Boolean.TRUE.equals(useDraft)));
    }

    /**
     * 按租户、应用 ID 与指定不可变历史版本 ID 解析运行期配置快照（Wave 1 G3 在途续跑与回退专用）。
     *
     * @param appId     应用 ID
     * @param versionId 不可变版本 ID
     * @param tenantId  租户标识
     * @return 指定历史版本的运行期配置
     */
    @GetMapping("/{appId}/versions/{versionId}/runtime")
    public R<AgentAppRuntimeConfig> getRuntimeConfigByVersion(@PathVariable("appId") UUID appId,
                                                              @PathVariable("versionId") UUID versionId,
                                                              @RequestParam("tenantId") String tenantId) {
        return R.ok(agentAppService.resolveRuntimeConfigByVersion(appId, versionId, tenantId));
    }

    /**
     * 按租户与应用编码获取最新已发布版本的运行期配置快照。
     *
     * @param appCode  应用编码
     * @param tenantId 租户标识
     * @return 运行期 Agent 应用配置
     */
    @GetMapping("/by-code/{appCode}/runtime")
    public R<AgentAppRuntimeConfig> getRuntimeConfigByCode(@PathVariable("appCode") String appCode,
                                                           @RequestParam("tenantId") String tenantId) {
        return R.ok(agentAppService.resolveRuntimeConfigByCode(appCode, tenantId));
    }

    /**
     * 获取当前租户下全部已发布且启用的 Agent 应用运行期配置列表。
     *
     * @param tenantId 租户标识
     * @return 已发布应用配置列表
     */
    @GetMapping("/published")
    public R<List<AgentAppRuntimeConfig>> listPublishedApps(@RequestParam("tenantId") String tenantId) {
        return R.ok(agentAppService.listPublishedRuntimeConfigs(tenantId));
    }

    /**
     * 按租户与资产类型查询角色白名单映射。
     *
     * @param assetType 资产类型（AGENT / TOOL / MCP / KB / SKILL）
     * @param tenantId  租户标识
     * @return 资产 ID 到授权角色列表的映射
     */
    @GetMapping("/grants/{assetType}")
    public R<Map<String, List<String>>> listAssetGrantMap(@PathVariable("assetType") String assetType,
                                                          @RequestParam("tenantId") String tenantId) {
        return R.ok(agentAppService.listAssetGrantMap(assetType, tenantId));
    }
}
