package com.cudx.cloud.api.admin.client;

import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Agent 应用控制面（{@code cudx-platform-admin}）内部声明式 HTTP 客户端。
 */
@HttpExchange("http://cudx-platform-admin/api/v1/agents/internal")
public interface AgentAppInternalClient {

    /**
     * 按租户与 Agent 应用 ID 获取其最新已发布（或调试草稿）的运行期配置。
     *
     * @param appId    Agent 应用 ID
     * @param tenantId 租户标识
     * @param useDraft 是否加载草稿版本（调试预览场景为 {@code true}）
     * @return 运行期 Agent 应用配置
     */
    @GetExchange("/{appId}/runtime")
    R<AgentAppRuntimeConfig> getRuntimeConfig(@PathVariable("appId") UUID appId,
                                              @RequestParam("tenantId") String tenantId,
                                              @RequestParam(value = "useDraft", required = false) Boolean useDraft);

    /**
     * 按租户、Agent 应用 ID 与不可变历史版本 ID 获取冻结的运行期配置（用于试点在途续跑与回退）。
     *
     * @param appId     Agent 应用 ID
     * @param versionId 不可变 Agent 版本 ID
     * @param tenantId  租户标识
     * @return 指定历史版本的运行期配置
     */
    @GetExchange("/{appId}/versions/{versionId}/runtime")
    R<AgentAppRuntimeConfig> getRuntimeConfigByVersion(@PathVariable("appId") UUID appId,
                                                       @PathVariable("versionId") UUID versionId,
                                                       @RequestParam("tenantId") String tenantId);

    /**
     * 按租户与应用编码获取其最新已发布的运行期配置。
     *
     * @param appCode  Agent 应用唯一编码
     * @param tenantId 租户标识
     * @return 运行期 Agent 应用配置
     */
    @GetExchange("/by-code/{appCode}/runtime")
    R<AgentAppRuntimeConfig> getRuntimeConfigByCode(@PathVariable("appCode") String appCode,
                                                    @RequestParam("tenantId") String tenantId);

    /**
     * 获取当前租户下所有已发布且启用的 Agent 应用简要运行期配置列表。
     *
     * @param tenantId 租户标识
     * @return 已发布应用配置列表
     */
    @GetExchange("/published")
    R<List<AgentAppRuntimeConfig>> listPublishedApps(@RequestParam("tenantId") String tenantId);

    /**
     * 查询指定租户下某类资产（如 {@code TOOL}）的角色白名单映射（key=assetId，value=已授权角色编码列表）。
     * 未出现在返回 Map 中的资产表示未配置角色白名单限制。
     *
     * @param assetType 资产类型（AGENT / TOOL / MCP / KB / SKILL）
     * @param tenantId  租户标识
     * @return 资产 ID 到授权角色列表的映射
     */
    @GetExchange("/grants/{assetType}")
    R<Map<String, List<String>>> listAssetGrantMap(@PathVariable("assetType") String assetType,
                                                   @RequestParam("tenantId") String tenantId);
}
