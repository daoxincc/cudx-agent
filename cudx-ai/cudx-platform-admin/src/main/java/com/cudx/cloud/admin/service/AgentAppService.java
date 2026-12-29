package com.cudx.cloud.admin.service;

import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 企业级 Agent 应用、版本发布与统一角色资产授权服务接口。
 */
public interface AgentAppService {

    /**
     * 创建或编辑 Agent 应用基础信息命令。
     *
     * @param appCode     应用编码（租户内唯一）
     * @param name        应用名称
     * @param icon        图标标识
     * @param description 应用描述
     * @param mode        执行模式（REACT / GRAPH / MULTI_AGENT）
     * @param visibility  可见范围（PRIVATE / ORG / TENANT）
     * @param status      状态（ACTIVE / DISABLED）
     */
    record SaveAppCommand(
            String appCode,
            String name,
            String icon,
            String description,
            String mode,
            String visibility,
            String status
    ) {}

    /**
     * 保存 Agent 应用草稿版本配置命令。
     *
     * @param modelDefinitionId    绑定的模型定义 ID
     * @param promptVersionId      绑定的 Prompt 版本 ID
     * @param systemPromptOverride 系统提示词覆盖内容
     * @param kbIds                绑定的知识库 ID 列表
     * @param skillNames           绑定的技能名称列表
     * @param toolCodes            绑定的外部业务接口编码列表
     * @param mcpServerIds         绑定的扩展 MCP 服务标识列表
     * @param memoryEnabled        是否启用三级记忆
     * @param webSearchEnabled     是否默认开启联网搜索
     * @param openingStatement     开场白文案
     * @param suggestedQuestions   推荐开场问题列表
     * @param temperature          可选模型采样温度覆盖（0.0~2.0，为空跟随默认）
     * @param topP                 可选核采样概率覆盖（0.0~1.0，为空跟随默认）
     * @param contextMaxMessages   可选历史上下文最大消息条数（为空跟随默认）
     * @param contextMaxChars      可选历史上下文最大字符数（为空跟随默认）
     */
    record SaveDraftCommand(
            UUID modelDefinitionId,
            UUID promptVersionId,
            String systemPromptOverride,
            List<UUID> kbIds,
            List<String> skillNames,
            List<String> toolCodes,
            List<String> mcpServerIds,
            boolean memoryEnabled,
            boolean webSearchEnabled,
            String openingStatement,
            List<String> suggestedQuestions,
            Double temperature,
            Double topP,
            Integer contextMaxMessages,
            Integer contextMaxChars
    ) {
        /** 兼容 11 参构造器：未显式指定推理与上下文覆盖参数时置为 {@code null}。 */
        public SaveDraftCommand(
                UUID modelDefinitionId,
                UUID promptVersionId,
                String systemPromptOverride,
                List<UUID> kbIds,
                List<String> skillNames,
                List<String> toolCodes,
                List<String> mcpServerIds,
                boolean memoryEnabled,
                boolean webSearchEnabled,
                String openingStatement,
                List<String> suggestedQuestions
        ) {
            this(modelDefinitionId, promptVersionId, systemPromptOverride, kbIds, skillNames,
                    toolCodes, mcpServerIds, memoryEnabled, webSearchEnabled, openingStatement,
                    suggestedQuestions, null, null, null, null);
        }
    }

    /** 查询当前租户下的全部 Agent 应用列表（管理视图）。 */
    List<Map<String, Object>> listApps(String keyword);

    /** 查询当前登录用户有权使用的已发布 Agent 应用列表（工作台切换视图）。 */
    List<Map<String, Object>> listWorkspaceApps();

    /** 查询指定 Agent 应用详情（含草稿配置、版本历史与授权角色）。 */
    Map<String, Object> getAppDetail(UUID appId);

    /** 创建新的 Agent 应用并初始化草稿版本。 */
    UUID createApp(SaveAppCommand cmd);

    /** 更新 Agent 应用基础信息。 */
    void updateAppMeta(UUID appId, SaveAppCommand cmd);

    /** 保存 Agent 应用草稿配置。 */
    void saveDraft(UUID appId, SaveDraftCommand cmd);

    /** 将当前草稿冻结发布为新的不可变正式版本。 */
    Map<String, Object> publishApp(UUID appId);

    /** 删除 Agent 应用及其全部版本与授权记录。 */
    void deleteApp(UUID appId);

    /** 查询指定资产已授权的角色编码列表。 */
    List<String> listAssetGrantRoles(String assetType, String assetId);

    /** 全量替换指定资产的授权角色列表。 */
    void updateAssetGrants(String assetType, String assetId, List<String> roleCodes);

    /** 内部接口：按租户与应用 ID 解析运行期配置快照（支持草稿调试）。 */
    AgentAppRuntimeConfig resolveRuntimeConfig(UUID appId, String tenantId, boolean useDraft);

    /** 内部接口：按租户、应用 ID 与不可变历史版本 ID 解析冻结的运行期配置快照（Wave 1 G3）。 */
    AgentAppRuntimeConfig resolveRuntimeConfigByVersion(UUID appId, UUID versionId, String tenantId);

    /** 内部接口：按租户与应用编码解析已发布版本的运行期配置快照。 */
    AgentAppRuntimeConfig resolveRuntimeConfigByCode(String appCode, String tenantId);

    /** 内部接口：按租户查询全部已发布应用的运行期配置列表。 */
    List<AgentAppRuntimeConfig> listPublishedRuntimeConfigs(String tenantId);

    /** 内部接口：按租户与资产类型查询全量角色白名单映射（key=assetId，value=角色编码列表）。 */
    Map<String, List<String>> listAssetGrantMap(String assetType, String tenantId);
}
