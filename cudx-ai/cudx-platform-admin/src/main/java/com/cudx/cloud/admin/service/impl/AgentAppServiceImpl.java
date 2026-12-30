package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.constant.AgentAppConstants;
import com.cudx.cloud.admin.entity.AgentAppEntity;
import com.cudx.cloud.admin.entity.AgentAppVersionAssetEntity;
import com.cudx.cloud.admin.entity.AgentAppVersionEntity;
import com.cudx.cloud.admin.entity.RoleAssetGrantEntity;
import com.cudx.cloud.admin.mapper.AgentAppMapper;
import com.cudx.cloud.admin.mapper.AgentAppVersionAssetMapper;
import com.cudx.cloud.admin.mapper.AgentAppVersionMapper;
import com.cudx.cloud.admin.mapper.RoleAssetGrantMapper;
import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.PromptRuntimeConfig;
import com.cudx.cloud.api.admin.enums.AgentMode;
import com.cudx.cloud.api.admin.enums.AssetType;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.enums.VisibilityScope;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 企业级 Agent 应用、不可变版本发布与统一角色资产授权服务实现。
 */
@Service
public class AgentAppServiceImpl implements AgentAppService {

    private static final Logger log = LoggerFactory.getLogger(AgentAppServiceImpl.class);

    private final AgentAppMapper appMapper;
    private final AgentAppVersionMapper versionMapper;
    private final AgentAppVersionAssetMapper versionAssetMapper;
    private final PromptService promptService;
    private final RoleAssetGrantMapper grantMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造 Agent 应用治理服务实现。
     *
     * @param appMapper          应用主表 Mapper
     * @param versionMapper      应用版本快照 Mapper
     * @param versionAssetMapper 应用版本多对多资产绑定 Mapper
     * @param promptService      Prompt 工坊业务服务
     * @param grantMapper        统一角色资产授权 Mapper
     * @param objectMapper       JSON 序列化工具
     */
    public AgentAppServiceImpl(AgentAppMapper appMapper,
                               AgentAppVersionMapper versionMapper,
                               AgentAppVersionAssetMapper versionAssetMapper,
                               PromptService promptService,
                               RoleAssetGrantMapper grantMapper,
                               ObjectMapper objectMapper) {
        this.appMapper = appMapper;
        this.versionMapper = versionMapper;
        this.versionAssetMapper = versionAssetMapper;
        this.promptService = promptService;
        this.grantMapper = grantMapper;
        this.objectMapper = objectMapper;
    }

    /** 查询当前租户下的全部 Agent 应用列表（管理视图）。 */
    @Override
    public List<Map<String, Object>> listApps(String keyword) {
        UserContext ctx = requireUser();
        LambdaQueryWrapper<AgentAppEntity> qw = new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getTenantId, ctx.tenantId())
                .orderByDesc(AgentAppEntity::getUpdatedAt);
        DataScopeHelper.apply(qw, ctx, AgentAppEntity::getOrgId, AgentAppEntity::getCreatedBy);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            qw.and(w -> w.like(AgentAppEntity::getName, kw)
                    .or().like(AgentAppEntity::getAppCode, kw)
                    .or().like(AgentAppEntity::getDescription, kw));
        }
        List<AgentAppEntity> apps = appMapper.selectList(qw);
        List<Map<String, Object>> result = new ArrayList<>(apps.size());
        for (AgentAppEntity app : apps) {
            result.add(toAppSummaryMap(app));
        }
        return result;
    }

    /** 查询当前登录用户有权使用的已发布 Agent 应用列表（工作台切换视图）。 */
    @Override
    public List<Map<String, Object>> listWorkspaceApps() {
        UserContext ctx = requireUser();
        List<AgentAppEntity> apps = appMapper.selectList(new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getTenantId, ctx.tenantId())
                .eq(AgentAppEntity::getStatus, EnableStatus.ACTIVE.name())
                .isNotNull(AgentAppEntity::getPublishedVersionId)
                .orderByDesc(AgentAppEntity::getUpdatedAt));
        List<AgentAppEntity> accessibleApps = new ArrayList<>();
        Map<UUID, AgentAppVersionEntity> pubVersions = new LinkedHashMap<>();
        Set<String> userRoles = ctx.roles() != null ? Set.copyOf(ctx.roles()) : Set.of();
        for (AgentAppEntity app : apps) {
            if (!canAccessApp(ctx, userRoles, app)) {
                continue;
            }
            AgentAppVersionEntity pub = versionMapper.selectById(app.getPublishedVersionId());
            if (pub == null) {
                continue;
            }
            accessibleApps.add(app);
            pubVersions.put(pub.getId(), pub);
        }
        Map<UUID, VersionAssets> assetsMap = loadVersionAssetsMap(pubVersions.keySet());
        List<Map<String, Object>> visible = new ArrayList<>(accessibleApps.size());
        for (AgentAppEntity app : accessibleApps) {
            AgentAppVersionEntity pub = pubVersions.get(app.getPublishedVersionId());
            if (pub == null) {
                continue;
            }
            VersionAssets assets = assetsMap.getOrDefault(pub.getId(), VersionAssets.EMPTY);
            Map<String, Object> item = toAppSummaryMap(app);
            item.put("openingStatement", pub.getOpeningStatement());
            item.put("suggestedQuestions", parseStringList(pub.getSuggestedQuestions()));
            item.put("modelDefinitionId", pub.getModelDefinitionId());
            item.put("kbIds", assets.kbIds());
            item.put("skillNames", assets.skillNames());
            item.put("toolCodes", assets.toolCodes());
            item.put("mcpServerIds", assets.mcpServerIds());
            item.put("webSearchEnabled", extractBool(pub.getGuardrailConfig(), "webSearchEnabled", false));
            item.put("memoryEnabled", extractBool(pub.getMemoryConfig(), "enabled", true));
            visible.add(item);
        }
        return visible;
    }

    /** 查询指定 Agent 应用详情（含草稿配置、版本历史与授权角色）。 */
    @Override
    public Map<String, Object> getAppDetail(UUID appId) {
        UserContext ctx = requireUser();
        AgentAppEntity app = requireManageableApp(appId, ctx);
        // 串行化同一应用的并发发布，避免并发读到相同最大版本号
        appMapper.acquirePublishLock("agent_app_publish:" + appId);
        AgentAppVersionEntity draft = findOrCreateDraft(app, ctx.userId());
        List<AgentAppVersionEntity> publishedVersions = versionMapper.selectList(new LambdaQueryWrapper<AgentAppVersionEntity>()
                .eq(AgentAppVersionEntity::getAppId, appId)
                .eq(AgentAppVersionEntity::getTenantId, ctx.tenantId())
                .eq(AgentAppVersionEntity::getDraft, false)
                .orderByDesc(AgentAppVersionEntity::getVersionNo));
        List<UUID> allVersionIds = new ArrayList<>(publishedVersions.size() + 1);
        allVersionIds.add(draft.getId());
        for (AgentAppVersionEntity v : publishedVersions) {
            allVersionIds.add(v.getId());
        }
        Map<UUID, VersionAssets> assetsMap = loadVersionAssetsMap(allVersionIds);
        List<Map<String, Object>> versions = publishedVersions.stream()
                .map(v -> toVersionMap(v, assetsMap.getOrDefault(v.getId(), VersionAssets.EMPTY)))
                .toList();
        List<String> grantedRoles = listAssetGrantRoles(AssetType.AGENT.name(), appId.toString());

        Map<String, Object> detail = toAppSummaryMap(app);
        detail.put("draft", toVersionMap(draft, assetsMap.getOrDefault(draft.getId(), VersionAssets.EMPTY)));
        detail.put("versions", versions);
        detail.put("grantedRoles", grantedRoles);
        return detail;
    }

    /** 创建新的 Agent 应用并初始化草稿版本。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新建 Agent 应用")
    public UUID createApp(SaveAppCommand cmd) {
        UserContext ctx = requireUser();
        validateAppCommand(cmd);
        String code = cmd.appCode().trim();
        Long dup = appMapper.selectCount(new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getTenantId, ctx.tenantId())
                .eq(AgentAppEntity::getAppCode, code));
        if (dup != null && dup > 0) {
            // Agent 应用编码已存在：{0}
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_CODE_EXISTS, code);
        }
        UUID appId = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        AgentAppEntity app = new AgentAppEntity();
        app.setId(appId);
        app.setTenantId(ctx.tenantId());
        app.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        app.setAppCode(code);
        app.setName(cmd.name().trim());
        app.setIcon(cmd.icon() != null && !cmd.icon().isBlank() ? cmd.icon().trim() : "Cpu");
        app.setDescription(cmd.description() != null ? cmd.description().trim() : "");
        app.setMode(AgentMode.parseOrDefault(cmd.mode()).name());
        app.setVisibility(normalizeVisibility(cmd.visibility()));
        app.setStatus(EnableStatus.ACTIVE.name());
        appMapper.insert(app);

        createEmptyDraft(app, ctx.userId());
        return appId;
    }

    /** 更新 Agent 应用基础信息。 */
    @Override
    @DataChangeAudit(value = "编辑 Agent 应用信息", snapshot = true)
    public void updateAppMeta(UUID appId, SaveAppCommand cmd) {
        UserContext ctx = requireUser();
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            // 应用名称不能为空
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_NAME_REQUIRED);
        }
        AgentAppEntity app = requireManageableApp(appId, ctx);
        app.setName(cmd.name().trim());
        if (cmd.icon() != null && !cmd.icon().isBlank()) {
            app.setIcon(cmd.icon().trim());
        }
        app.setDescription(cmd.description() != null ? cmd.description().trim() : "");
        if (cmd.mode() != null && !cmd.mode().isBlank()) {
            app.setMode(AgentMode.parseOrDefault(cmd.mode()).name());
        }
        if (cmd.visibility() != null && !cmd.visibility().isBlank()) {
            app.setVisibility(normalizeVisibility(cmd.visibility()));
        }
        if (cmd.status() != null && !cmd.status().isBlank()) {
            app.setStatus(EnableStatus.DISABLED.name().equalsIgnoreCase(cmd.status())
                    ? EnableStatus.DISABLED.name() : EnableStatus.ACTIVE.name());
        }
        appMapper.updateById(app);
    }

    /** 保存 Agent 应用草稿配置。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("保存 Agent 应用草稿")
    public void saveDraft(UUID appId, SaveDraftCommand cmd) {
        UserContext ctx = requireUser();
        AgentAppEntity app = requireManageableApp(appId, ctx);
        // 串行化同一应用的并发发布，避免并发读到相同最大版本号
        appMapper.acquirePublishLock("agent_app_publish:" + appId);
        AgentAppVersionEntity draft = findOrCreateDraft(app, ctx.userId());
        OffsetDateTime now = OffsetDateTime.now();

        draft.setModelDefinitionId(cmd.modelDefinitionId());
        draft.setPromptVersionId(cmd.promptVersionId());
        draft.setSystemPromptOverride(cmd.systemPromptOverride() != null ? cmd.systemPromptOverride() : "");
        Map<String, Object> memoryCfg = new LinkedHashMap<>();
        memoryCfg.put("enabled", cmd.memoryEnabled());
        memoryCfg.put("rollingSummary", cmd.memoryEnabled());
        memoryCfg.put("longTermMemory", cmd.memoryEnabled());
        if (cmd.temperature() != null && cmd.temperature() >= 0.0 && cmd.temperature() <= 2.0) {
            memoryCfg.put("temperature", cmd.temperature());
        }
        if (cmd.topP() != null && cmd.topP() > 0.0 && cmd.topP() <= 1.0) {
            memoryCfg.put("topP", cmd.topP());
        }
        if (cmd.contextMaxMessages() != null && cmd.contextMaxMessages() >= 0) {
            memoryCfg.put("contextMaxMessages", cmd.contextMaxMessages());
        }
        if (cmd.contextMaxChars() != null && cmd.contextMaxChars() >= 1000) {
            memoryCfg.put("contextMaxChars", cmd.contextMaxChars());
        }
        draft.setMemoryConfig(toJson(memoryCfg, "{}"));
        draft.setGuardrailConfig(toJson(Map.of(
                "webSearchEnabled", cmd.webSearchEnabled()
        ), "{}"));
        draft.setOpeningStatement(cmd.openingStatement() != null ? cmd.openingStatement() : "");
        draft.setSuggestedQuestions(toJson(cmd.suggestedQuestions() != null ? cmd.suggestedQuestions() : List.of(), "[]"));
        versionMapper.updateById(draft);
        // MyBatis-Plus 默认非空更新策略会忽略 null，显式同步可清空的模型与提示词绑定列
        versionMapper.update(new LambdaUpdateWrapper<AgentAppVersionEntity>()
                .eq(AgentAppVersionEntity::getId, draft.getId())
                .set(AgentAppVersionEntity::getModelDefinitionId, cmd.modelDefinitionId())
                .set(AgentAppVersionEntity::getPromptVersionId, cmd.promptVersionId()));
        replaceVersionAssets(draft, new VersionAssets(
                cmd.kbIds() != null ? cmd.kbIds() : List.of(),
                cmd.skillNames() != null ? cmd.skillNames() : List.of(),
                cmd.toolCodes() != null ? cmd.toolCodes() : List.of(),
                cmd.mcpServerIds() != null ? cmd.mcpServerIds() : List.of()
        ));

        appMapper.update(new LambdaUpdateWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getId, appId)
                .set(AgentAppEntity::getUpdatedAt, now));
    }

    /** 将当前草稿冻结发布为新的不可变正式版本。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "发布 Agent 应用新版本", snapshot = true)
    public Map<String, Object> publishApp(UUID appId) {
        UserContext ctx = requireUser();
        AgentAppEntity app = requireManageableApp(appId, ctx);
        // 串行化同一应用的并发发布，避免并发读到相同最大版本号
        appMapper.acquirePublishLock("agent_app_publish:" + appId);
        AgentAppVersionEntity draft = findOrCreateDraft(app, ctx.userId());

        List<AgentAppVersionEntity> published = versionMapper.selectList(new LambdaQueryWrapper<AgentAppVersionEntity>()
                .eq(AgentAppVersionEntity::getAppId, appId)
                .eq(AgentAppVersionEntity::getTenantId, ctx.tenantId())
                .eq(AgentAppVersionEntity::getDraft, false)
                .orderByDesc(AgentAppVersionEntity::getVersionNo));
        int nextVersionNo = published.isEmpty() ? 1 : (published.getFirst().getVersionNo() + 1);
        UUID newVersionId = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();

        AgentAppVersionEntity snapshot = new AgentAppVersionEntity();
        snapshot.setId(newVersionId);
        snapshot.setTenantId(ctx.tenantId());
        snapshot.setAppId(appId);
        snapshot.setVersionNo(nextVersionNo);
        snapshot.setDraft(false);
        snapshot.setModelDefinitionId(draft.getModelDefinitionId());
        snapshot.setPromptVersionId(draft.getPromptVersionId());
        snapshot.setSystemPromptOverride(draft.getSystemPromptOverride());
        snapshot.setMemoryConfig(draft.getMemoryConfig());
        snapshot.setGuardrailConfig(draft.getGuardrailConfig());
        snapshot.setGraphDsl(draft.getGraphDsl());
        snapshot.setOpeningStatement(draft.getOpeningStatement());
        snapshot.setSuggestedQuestions(draft.getSuggestedQuestions());
        snapshot.setPublishedAt(now);
        versionMapper.insert(snapshot);
        replaceVersionAssets(snapshot, loadVersionAssets(draft.getId()));

        appMapper.update(new LambdaUpdateWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getId, appId)
                .set(AgentAppEntity::getPublishedVersionId, newVersionId)
                .set(AgentAppEntity::getUpdatedAt, now));
        return Map.of("versionId", newVersionId, "versionNo", nextVersionNo);
    }

    /** 删除 Agent 应用及其全部版本与授权记录。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除 Agent 应用", snapshot = true)
    public void deleteApp(UUID appId) {
        UserContext ctx = requireUser();
        requireManageableApp(appId, ctx);
        versionAssetMapper.delete(new LambdaQueryWrapper<AgentAppVersionAssetEntity>()
                .eq(AgentAppVersionAssetEntity::getAppId, appId)
                .eq(AgentAppVersionAssetEntity::getTenantId, ctx.tenantId()));
        versionMapper.delete(new LambdaQueryWrapper<AgentAppVersionEntity>()
                .eq(AgentAppVersionEntity::getAppId, appId)
                .eq(AgentAppVersionEntity::getTenantId, ctx.tenantId()));
        grantMapper.delete(new LambdaQueryWrapper<RoleAssetGrantEntity>()
                .eq(RoleAssetGrantEntity::getTenantId, ctx.tenantId())
                .eq(RoleAssetGrantEntity::getAssetType, AssetType.AGENT.name())
                .eq(RoleAssetGrantEntity::getAssetId, appId.toString()));
        appMapper.delete(new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getId, appId)
                .eq(AgentAppEntity::getTenantId, ctx.tenantId()));
    }

    /** 查询指定资产已授权的角色编码列表。 */
    @Override
    public List<String> listAssetGrantRoles(String assetType, String assetId) {
        UserContext ctx = requireUser();
        String normalizedType = AssetType.parseStrict(assetType).name();
        return grantMapper.selectList(new LambdaQueryWrapper<RoleAssetGrantEntity>()
                        .eq(RoleAssetGrantEntity::getTenantId, ctx.tenantId())
                        .eq(RoleAssetGrantEntity::getAssetType, normalizedType)
                        .eq(RoleAssetGrantEntity::getAssetId, assetId))
                .stream()
                .map(RoleAssetGrantEntity::getRoleCode)
                .distinct()
                .toList();
    }

    /** 全量替换指定资产的授权角色列表。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "更新角色资产授权", snapshot = true)
    public void updateAssetGrants(String assetType, String assetId, List<String> roleCodes) {
        UserContext ctx = requireUser();
        String normalizedType = AssetType.parseStrict(assetType).name();
        if (AssetType.AGENT.name().equals(normalizedType) && assetId != null && !assetId.isBlank()) {
            try {
                requireManageableApp(UUID.fromString(assetId.trim()), ctx);
            } catch (IllegalArgumentException ex) {
                // 无效的 Agent 应用 ID
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_ID_INVALID);
            }
        }
        grantMapper.delete(new LambdaQueryWrapper<RoleAssetGrantEntity>()
                .eq(RoleAssetGrantEntity::getTenantId, ctx.tenantId())
                .eq(RoleAssetGrantEntity::getAssetType, normalizedType)
                .eq(RoleAssetGrantEntity::getAssetId, assetId));
        if (roleCodes == null || roleCodes.isEmpty()) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        for (String role : roleCodes.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList()) {
            RoleAssetGrantEntity entity = new RoleAssetGrantEntity();
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(ctx.tenantId());
            entity.setRoleCode(role);
            entity.setAssetType(normalizedType);
            entity.setAssetId(assetId);
            grantMapper.insert(entity);
        }
    }

    /** 内部接口：按租户与应用 ID 解析运行期配置快照（支持草稿调试，并校验调用用户访问权限）。 */
    @Override
    public AgentAppRuntimeConfig resolveRuntimeConfig(UUID appId, String tenantId, boolean useDraft) {
        if (tenantId == null || tenantId.isBlank()) {
            // 租户标识不能为空
            throw BusinessException.of(PlatformAdminErrorCode.TENANT_ID_REQUIRED);
        }
        AgentAppEntity app = requireApp(appId, tenantId.trim());
        assertCallerCanAccessApp(app, useDraft);
        if (!useDraft && !EnableStatus.ACTIVE.name().equalsIgnoreCase(app.getStatus())) {
            // 该 Agent 应用已停用，无法运行
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_DISABLED);
        }
        AgentAppVersionEntity version = null;
        if (useDraft) {
            version = versionMapper.selectOne(new LambdaQueryWrapper<AgentAppVersionEntity>()
                    .eq(AgentAppVersionEntity::getAppId, appId)
                    .eq(AgentAppVersionEntity::getTenantId, tenantId.trim())
                    .eq(AgentAppVersionEntity::getDraft, true));
        }
        if (version == null && app.getPublishedVersionId() != null) {
            version = versionMapper.selectById(app.getPublishedVersionId());
        }
        if (version == null) {
            // 该 Agent 应用尚未发布可用版本
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_UNPUBLISHED);
        }
        return toRuntimeConfig(app, version);
    }

    /** 内部接口：按租户、应用 ID 与不可变历史版本 ID 解析运行期配置快照（不受后续发布或草稿修改影响）。 */
    @Override
    public AgentAppRuntimeConfig resolveRuntimeConfigByVersion(UUID appId, UUID versionId, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 租户标识不能为空
            throw BusinessException.of(PlatformAdminErrorCode.TENANT_ID_REQUIRED);
        }
        if (versionId == null) {
            return resolveRuntimeConfig(appId, tenantId, false);
        }
        AgentAppEntity app = requireApp(appId, tenantId.trim());
        assertCallerCanAccessApp(app, false);
        AgentAppVersionEntity version = versionMapper.selectOne(new LambdaQueryWrapper<AgentAppVersionEntity>()
                .eq(AgentAppVersionEntity::getId, versionId)
                .eq(AgentAppVersionEntity::getAppId, appId)
                .eq(AgentAppVersionEntity::getTenantId, tenantId.trim()));
        if (version == null) {
            // 指定的 Agent 历史版本不存在或不属于该应用
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_VERSION_NOT_FOUND);
        }
        return toRuntimeConfig(app, version);
    }

    /** 内部接口：按租户与应用编码解析已发布版本的运行期配置快照（存在用户上下文时校验访问权限）。 */
    @Override
    public AgentAppRuntimeConfig resolveRuntimeConfigByCode(String appCode, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 租户标识不能为空
            throw BusinessException.of(PlatformAdminErrorCode.TENANT_ID_REQUIRED);
        }
        if (appCode == null || appCode.isBlank()) {
            // 应用编码不能为空
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_CODE_REQUIRED);
        }
        AgentAppEntity app = appMapper.selectOne(new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getTenantId, tenantId.trim())
                .eq(AgentAppEntity::getAppCode, appCode.trim()));
        if (app == null) {
            // Agent 应用不存在：{0}
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_NOT_FOUND_BY_CODE, appCode);
        }
        assertCallerCanAccessApp(app, false);
        if (!EnableStatus.ACTIVE.name().equalsIgnoreCase(app.getStatus())) {
            // 该 Agent 应用已停用，无法运行：{0}
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_DISABLED_WITH_CODE, appCode);
        }
        if (app.getPublishedVersionId() == null) {
            // 该 Agent 应用尚未发布可用版本：{0}
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_UNPUBLISHED_WITH_CODE, appCode);
        }
        AgentAppVersionEntity pub = versionMapper.selectById(app.getPublishedVersionId());
        if (pub == null) {
            // Agent 应用已发布版本不存在：{0}
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_PUBLISHED_VERSION_NOT_FOUND, appCode);
        }
        return toRuntimeConfig(app, pub);
    }

    /**
     * 若当前请求携带已认证的用户上下文，校验该用户是否有权访问目标 Agent 应用（防止跨角色/私有应用 IDOR 越权）。
     *
     * @param app      目标 Agent 应用实体
     * @param useDraft 是否尝试调试草稿版本
     */
    private void assertCallerCanAccessApp(AgentAppEntity app, boolean useDraft) {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            return;
        }
        if (!Objects.equals(ctx.tenantId(), app.getTenantId())) {
            // 无权跨租户访问该 Agent 应用
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_CROSS_TENANT_FORBIDDEN);
        }
        Set<String> userRoles = ctx.roles() != null ? ctx.roles() : Set.of();
        if (!canAccessApp(ctx, userRoles, app)) {
            // 无权访问该 Agent 应用
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_ACCESS_DENIED);
        }
        if (useDraft && !ctx.admin() && !Objects.equals(ctx.userId(), app.getCreatedBy())
                && !ctx.hasAnyPermission("agent:app:manage", "agent:app:edit", "ai:app:manage")) {
            // 无权调试该 Agent 应用的草稿版本
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_DRAFT_DEBUG_FORBIDDEN);
        }
    }

    /** 内部接口：按租户查询全部已发布应用的运行期配置列表。 */
    @Override
    public List<AgentAppRuntimeConfig> listPublishedRuntimeConfigs(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return List.of();
        }
        List<AgentAppEntity> apps = appMapper.selectList(new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getTenantId, tenantId.trim())
                .eq(AgentAppEntity::getStatus, EnableStatus.ACTIVE.name())
                .isNotNull(AgentAppEntity::getPublishedVersionId)
                .orderByDesc(AgentAppEntity::getUpdatedAt));
        Map<UUID, AgentAppVersionEntity> pubMap = new LinkedHashMap<>();
        List<AgentAppEntity> validApps = new ArrayList<>();
        for (AgentAppEntity app : apps) {
            AgentAppVersionEntity pub = versionMapper.selectById(app.getPublishedVersionId());
            if (pub != null) {
                pubMap.put(pub.getId(), pub);
                validApps.add(app);
            }
        }
        Map<UUID, VersionAssets> assetsMap = loadVersionAssetsMap(pubMap.keySet());
        List<AgentAppRuntimeConfig> out = new ArrayList<>(validApps.size());
        for (AgentAppEntity app : validApps) {
            AgentAppVersionEntity pub = pubMap.get(app.getPublishedVersionId());
            if (pub != null) {
                out.add(toRuntimeConfig(app, pub, assetsMap.getOrDefault(pub.getId(), VersionAssets.EMPTY)));
            }
        }
        return out;
    }

    /** 内部接口：按租户与资产类型查询全量角色白名单映射。 */
    @Override
    public Map<String, List<String>> listAssetGrantMap(String assetType, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return Map.of();
        }
        String normalizedType = AssetType.parseStrict(assetType).name();
        List<RoleAssetGrantEntity> grants = grantMapper.selectList(new LambdaQueryWrapper<RoleAssetGrantEntity>()
                .eq(RoleAssetGrantEntity::getTenantId, tenantId.trim())
                .eq(RoleAssetGrantEntity::getAssetType, normalizedType));
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (RoleAssetGrantEntity grant : grants) {
            if (grant.getAssetId() == null || grant.getRoleCode() == null) {
                continue;
            }
            result.computeIfAbsent(grant.getAssetId(), k -> new ArrayList<>()).add(grant.getRoleCode());
        }
        return result;
    }

    /**
     * 将应用与版本快照合并为运行期配置（单版本重载，自动加载版本绑定资产）。
     *
     * @param app Agent 应用主实体
     * @param v   Agent 应用版本实体
     * @return 运行期配置快照
     */
    private AgentAppRuntimeConfig toRuntimeConfig(AgentAppEntity app, AgentAppVersionEntity v) {
        return toRuntimeConfig(app, v, loadVersionAssets(v.getId()));
    }

    /**
     * 将应用与版本快照合并为运行期配置（合并绑定的 Prompt 模板正文、用户模板、模型参数与业务工具）。
     *
     * @param app    Agent 应用主实体
     * @param v      Agent 应用版本实体
     * @param assets 该版本绑定的多对多资产集合
     * @return 运行期配置快照
     */
    private AgentAppRuntimeConfig toRuntimeConfig(AgentAppEntity app, AgentAppVersionEntity v, VersionAssets assets) {
        StringBuilder promptBuilder = new StringBuilder();
        String promptCode = "";
        int promptVersionNo = 0;
        String userPromptTemplate = "";
        List<String> promptVariables = List.of();
        Map<String, Object> modelParams = Map.of();
        if (v.getPromptVersionId() != null) {
            try {
                PromptRuntimeConfig pv = promptService.getByVersionId(v.getPromptVersionId(), app.getTenantId());
                promptCode = pv.code();
                promptVersionNo = pv.versionNo();
                userPromptTemplate = pv.userPromptTemplate();
                promptVariables = pv.variables();
                modelParams = pv.modelParams();
                if (pv.systemPrompt() != null && !pv.systemPrompt().isBlank()) {
                    promptBuilder.append(pv.systemPrompt().trim());
                }
            } catch (Exception ex) {
                log.warn("加载 Agent 应用关联的 Prompt 版本失败，将仅使用覆盖提示词: appId={}, promptVersionId={}, reason={}",
                        app.getId(), v.getPromptVersionId(), ex.getMessage());
            }
        }
        if (v.getSystemPromptOverride() != null && !v.getSystemPromptOverride().isBlank()) {
            if (!promptBuilder.isEmpty()) {
                promptBuilder.append("\n\n");
            }
            promptBuilder.append(v.getSystemPromptOverride().trim());
        }
        Map<String, Object> mergedModelParams = new LinkedHashMap<>(modelParams);
        Double appTemperature = extractOptionalDouble(v.getMemoryConfig(), "temperature");
        Double appTopP = extractOptionalDouble(v.getMemoryConfig(), "topP");
        if (appTemperature != null) {
            mergedModelParams.put("temperature", appTemperature);
        }
        if (appTopP != null) {
            mergedModelParams.put("topP", appTopP);
        }
        Integer contextMaxMessages = extractOptionalInt(v.getMemoryConfig(), "contextMaxMessages");
        Integer contextMaxChars = extractOptionalInt(v.getMemoryConfig(), "contextMaxChars");
        return new AgentAppRuntimeConfig(
                app.getId(),
                app.getAppCode(),
                app.getName(),
                v.getId(),
                v.getVersionNo() != null ? v.getVersionNo() : 0,
                AgentMode.parseOrDefault(app.getMode()),
                v.getModelDefinitionId(),
                promptCode,
                promptVersionNo,
                promptBuilder.toString(),
                userPromptTemplate,
                promptVariables,
                mergedModelParams,
                assets.kbIds(),
                assets.skillNames(),
                assets.toolCodes(),
                assets.mcpServerIds(),
                extractBool(v.getMemoryConfig(), "enabled", true),
                extractBool(v.getGuardrailConfig(), "webSearchEnabled", false),
                v.getOpeningStatement() != null ? v.getOpeningStatement() : "",
                parseStringList(v.getSuggestedQuestions()),
                contextMaxMessages,
                contextMaxChars
        );
    }

    /**
     * 校验当前用户是否对指定应用具备工作台访问权限（角色白名单与可见性/组织数据权限取交集）。
     *
     * @param ctx       当前登录用户上下文
     * @param userRoles 当前用户角色编码集合
     * @param app       目标 Agent 应用实体
     * @return 允许访问返回 {@code true}
     */
    private boolean canAccessApp(UserContext ctx, Set<String> userRoles, AgentAppEntity app) {
        if (ctx.admin() || ctx.matchesCreator(app.getCreatedBy())) {
            return true;
        }
        // 1. 若该应用配置了角色白名单，必须先命中白名单
        List<String> grantedRoles = grantMapper.selectList(new LambdaQueryWrapper<RoleAssetGrantEntity>()
                        .eq(RoleAssetGrantEntity::getTenantId, ctx.tenantId())
                        .eq(RoleAssetGrantEntity::getAssetType, AssetType.AGENT.name())
                        .eq(RoleAssetGrantEntity::getAssetId, app.getId().toString()))
                .stream().map(RoleAssetGrantEntity::getRoleCode).toList();
        if (!grantedRoles.isEmpty() && grantedRoles.stream().noneMatch(userRoles::contains)) {
            return false;
        }
        // 2. 再按可见性范围与组织数据权限校验：PRIVATE 仅创建人/管理员；TENANT 同租户放行；ORG 走五级数据权限
        if (VisibilityScope.PRIVATE.matches(app.getVisibility())) {
            return false;
        }
        if (VisibilityScope.TENANT.matches(app.getVisibility())) {
            return true;
        }
        return DataScopeValidator.canAccess(ctx, app.getOrgId(), app.getCreatedBy());
    }

    /**
     * 查询或自动补建应用的草稿版本。
     *
     * @param app    Agent 应用主实体
     * @param userId 操作用户 ID
     * @return 既有或新建的草稿版本实体
     */
    private AgentAppVersionEntity findOrCreateDraft(AgentAppEntity app, String userId) {
        AgentAppVersionEntity draft = versionMapper.selectOne(new LambdaQueryWrapper<AgentAppVersionEntity>()
                .eq(AgentAppVersionEntity::getAppId, app.getId())
                .eq(AgentAppVersionEntity::getTenantId, app.getTenantId())
                .eq(AgentAppVersionEntity::getDraft, true));
        return draft != null ? draft : createEmptyDraft(app, userId);
    }

    /**
     * 为应用初始化默认草稿记录。
     *
     * @param app    Agent 应用主实体
     * @param userId 操作用户 ID
     * @return 新建的草稿版本实体
     */
    private AgentAppVersionEntity createEmptyDraft(AgentAppEntity app, String userId) {
        OffsetDateTime now = OffsetDateTime.now();
        AgentAppVersionEntity draft = new AgentAppVersionEntity();
        draft.setId(UuidV7Util.nextId());
        draft.setTenantId(app.getTenantId());
        draft.setAppId(app.getId());
        draft.setVersionNo(AgentAppConstants.DRAFT_VERSION_NO);
        draft.setDraft(true);
        draft.setSystemPromptOverride("你是一名专业的企业智能助手，请基于企业知识库与授权能力严谨作答。");
        draft.setMemoryConfig("{\"enabled\":true,\"rollingSummary\":true,\"longTermMemory\":true}");
        draft.setGuardrailConfig("{\"webSearchEnabled\":false}");
        draft.setGraphDsl("{}");
        draft.setOpeningStatement("你好！我是" + app.getName() + "，请问有什么可以帮你？");
        draft.setSuggestedQuestions("[]");
        versionMapper.insert(draft);
        return draft;
    }

    /**
     * 将应用主实体映射为前端列表摘要。
     *
     * @param app Agent 应用主实体
     * @return 前端列表摘要 Map
     */
    private Map<String, Object> toAppSummaryMap(AgentAppEntity app) {
        AgentAppVersionEntity pub = app.getPublishedVersionId() != null
                ? versionMapper.selectById(app.getPublishedVersionId()) : null;
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", app.getId());
        item.put("appCode", app.getAppCode());
        item.put("name", app.getName());
        item.put("icon", app.getIcon());
        item.put("description", app.getDescription());
        item.put("mode", app.getMode());
        item.put("visibility", app.getVisibility());
        item.put("status", app.getStatus());
        item.put("publishedVersionId", app.getPublishedVersionId());
        item.put("publishedVersionNo", pub != null ? pub.getVersionNo() : null);
        item.put("publishedAt", pub != null ? pub.getPublishedAt() : null);
        item.put("createdBy", app.getCreatedBy());
        item.put("createdAt", app.getCreatedAt());
        item.put("updatedAt", app.getUpdatedAt());
        return item;
    }

    /**
     * 将应用版本实体映射为前端详情对象。
     *
     * @param v      Agent 应用版本实体
     * @param assets 该版本绑定的多对多资产集合
     * @return 前端版本详情 Map
     */
    private Map<String, Object> toVersionMap(AgentAppVersionEntity v, VersionAssets assets) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", v.getId());
        item.put("appId", v.getAppId());
        item.put("versionNo", v.getVersionNo());
        item.put("isDraft", Boolean.TRUE.equals(v.getDraft()));
        item.put("modelDefinitionId", v.getModelDefinitionId());
        item.put("promptVersionId", v.getPromptVersionId());
        item.put("systemPromptOverride", v.getSystemPromptOverride());
        item.put("kbIds", assets.kbIds());
        item.put("skillNames", assets.skillNames());
        item.put("toolCodes", assets.toolCodes());
        item.put("mcpServerIds", assets.mcpServerIds());
        item.put("memoryEnabled", extractBool(v.getMemoryConfig(), "enabled", true));
        item.put("webSearchEnabled", extractBool(v.getGuardrailConfig(), "webSearchEnabled", false));
        item.put("temperature", extractOptionalDouble(v.getMemoryConfig(), "temperature"));
        item.put("topP", extractOptionalDouble(v.getMemoryConfig(), "topP"));
        item.put("contextMaxMessages", extractOptionalInt(v.getMemoryConfig(), "contextMaxMessages"));
        item.put("contextMaxChars", extractOptionalInt(v.getMemoryConfig(), "contextMaxChars"));
        item.put("openingStatement", v.getOpeningStatement());
        item.put("suggestedQuestions", parseStringList(v.getSuggestedQuestions()));
        item.put("publishedAt", v.getPublishedAt());
        item.put("updatedAt", v.getUpdatedAt());
        return item;
    }

    /**
     * 校验创建应用命令参数。
     *
     * @param cmd Agent 应用保存命令
     */
    private void validateAppCommand(SaveAppCommand cmd) {
        if (cmd == null || cmd.appCode() == null || cmd.appCode().isBlank()) {
            // 应用编码不能为空
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_CODE_REQUIRED);
        }
        if (cmd.name() == null || cmd.name().isBlank()) {
            // 应用名称不能为空
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_NAME_REQUIRED);
        }
    }

    /**
     * 按租户查询并校验应用存在性及当前用户的数据权限管理范围。
     *
     * @param appId Agent 应用主键
     * @param ctx   当前登录用户上下文
     * @return 已校验管理权限的 Agent 应用实体
     */
    private AgentAppEntity requireManageableApp(UUID appId, UserContext ctx) {
        AgentAppEntity app = requireApp(appId, ctx.tenantId());
        DataScopeValidator.assertCanAccess(ctx, app.getOrgId(), app.getCreatedBy());
        return app;
    }

    /**
     * 按租户查询并校验应用存在性。
     *
     * @param appId    Agent 应用主键
     * @param tenantId 租户标识
     * @return 校验存在的 Agent 应用实体
     */
    private AgentAppEntity requireApp(UUID appId, String tenantId) {
        AgentAppEntity app = appMapper.selectOne(new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getId, appId)
                .eq(AgentAppEntity::getTenantId, tenantId));
        if (app == null) {
            // Agent 应用不存在或无权操作
            throw BusinessException.of(PlatformAdminErrorCode.AGENT_NOT_FOUND);
        }
        return app;
    }

    /**
     * 获取当前已认证用户上下文。
     *
     * @return 当前已认证用户上下文
     */
    private UserContext requireUser() {
        UserContextHolder.requireTenantId();
        return UserContextHolder.requireUser();
    }

    /**
     * 规范化可见性枚举。
     *
     * @param visibility 原始可见性字符串
     * @return 规范化后的可见性枚举名称
     */
    private String normalizeVisibility(String visibility) {
        return VisibilityScope.parseOrDefault(visibility, VisibilityScope.TENANT).name();
    }

    /**
     * 序列化对象为 JSON 字符串。
     *
     * @param obj      待序列化对象
     * @param fallback 序列化失败时的回退 JSON 字符串
     * @return JSON 字符串
     */
    private String toJson(Object obj, String fallback) {
        return JsonSupport.toJson(objectMapper, obj, fallback);
    }

    /**
     * 解析字符串列表 JSON。
     *
     * @param json JSON 数组字符串
     * @return 解析后的字符串列表
     */
    private List<String> parseStringList(String json) {
        return JsonSupport.readStringList(objectMapper, json);
    }

    /** 单版本多对多资产绑定聚合快照。 */
    private record VersionAssets(
            List<UUID> kbIds,
            List<String> skillNames,
            List<String> toolCodes,
            List<String> mcpServerIds
    ) {
        private static final VersionAssets EMPTY = new VersionAssets(List.of(), List.of(), List.of(), List.of());
    }

    /**
     * 加载单个版本绑定的多对多资产集合。
     *
     * @param versionId 应用版本主键
     * @return 该版本绑定的资产聚合快照
     */
    private VersionAssets loadVersionAssets(UUID versionId) {
        if (versionId == null) {
            return VersionAssets.EMPTY;
        }
        return loadVersionAssetsMap(List.of(versionId)).getOrDefault(versionId, VersionAssets.EMPTY);
    }

    /**
     * 批量加载多个版本绑定的多对多资产集合（避免 N+1 查询）。
     *
     * @param versionIds 应用版本主键集合
     * @return 版本主键到资产聚合快照的映射
     */
    private Map<UUID, VersionAssets> loadVersionAssetsMap(Collection<UUID> versionIds) {
        if (versionIds == null || versionIds.isEmpty()) {
            return Map.of();
        }
        List<AgentAppVersionAssetEntity> rows = versionAssetMapper.selectList(
                new LambdaQueryWrapper<AgentAppVersionAssetEntity>()
                        .in(AgentAppVersionAssetEntity::getVersionId, versionIds)
                        .orderByAsc(AgentAppVersionAssetEntity::getSortOrder)
                        .orderByAsc(AgentAppVersionAssetEntity::getCreatedAt));
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<UUID>> kbMap = new LinkedHashMap<>();
        Map<UUID, List<String>> skillMap = new LinkedHashMap<>();
        Map<UUID, List<String>> toolMap = new LinkedHashMap<>();
        Map<UUID, List<String>> mcpMap = new LinkedHashMap<>();
        Set<UUID> touchedVersions = new LinkedHashSet<>();
        for (AgentAppVersionAssetEntity row : rows) {
            if (row.getVersionId() == null || row.getAssetType() == null || row.getAssetId() == null) {
                continue;
            }
            UUID verId = row.getVersionId();
            touchedVersions.add(verId);
            String type = row.getAssetType();
            String assetId = row.getAssetId().trim();
            if (assetId.isEmpty()) {
                continue;
            }
            if (AssetType.KB.name().equals(type)) {
                try {
                    kbMap.computeIfAbsent(verId, k -> new ArrayList<>()).add(UUID.fromString(assetId));
                } catch (IllegalArgumentException ex) {
                    log.warn("忽略非法知识库 UUID 绑定记录: versionId={}, assetId={}", verId, assetId);
                }
            } else if (AssetType.SKILL.name().equals(type)) {
                skillMap.computeIfAbsent(verId, k -> new ArrayList<>()).add(assetId);
            } else if (AssetType.TOOL.name().equals(type)) {
                toolMap.computeIfAbsent(verId, k -> new ArrayList<>()).add(assetId);
            } else if (AssetType.MCP.name().equals(type)) {
                mcpMap.computeIfAbsent(verId, k -> new ArrayList<>()).add(assetId);
            }
        }
        Map<UUID, VersionAssets> result = new LinkedHashMap<>(touchedVersions.size());
        for (UUID verId : touchedVersions) {
            result.put(verId, new VersionAssets(
                    List.copyOf(kbMap.getOrDefault(verId, List.of())),
                    List.copyOf(skillMap.getOrDefault(verId, List.of())),
                    List.copyOf(toolMap.getOrDefault(verId, List.of())),
                    List.copyOf(mcpMap.getOrDefault(verId, List.of()))
            ));
        }
        return result;
    }

    /**
     * 全量替换指定版本的多对多资产绑定记录。
     *
     * @param version 目标应用版本实体
     * @param assets  新的版本资产聚合快照
     */
    private void replaceVersionAssets(AgentAppVersionEntity version, VersionAssets assets) {
        versionAssetMapper.delete(new LambdaQueryWrapper<AgentAppVersionAssetEntity>()
                .eq(AgentAppVersionAssetEntity::getVersionId, version.getId()));
        if (assets == null) {
            return;
        }
        List<String> kbStrings = assets.kbIds().stream().filter(Objects::nonNull).map(UUID::toString).toList();
        insertAssetBindings(version, AssetType.KB, kbStrings);
        insertAssetBindings(version, AssetType.SKILL, assets.skillNames());
        insertAssetBindings(version, AssetType.TOOL, assets.toolCodes());
        insertAssetBindings(version, AssetType.MCP, assets.mcpServerIds());
    }

    /**
     * 按顺序批量写入指定类型的版本资产关联行（自动去重）。
     *
     * @param version   目标应用版本实体
     * @param assetType 资产类型枚举
     * @param assetIds  资产标识列表
     */
    private void insertAssetBindings(AgentAppVersionEntity version, AssetType assetType, List<String> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) {
            return;
        }
        List<String> uniqueIds = assetIds.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        OffsetDateTime now = OffsetDateTime.now();
        for (int i = 0; i < uniqueIds.size(); i++) {
            AgentAppVersionAssetEntity entity = new AgentAppVersionAssetEntity();
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(version.getTenantId());
            entity.setAppId(version.getAppId());
            entity.setVersionId(version.getId());
            entity.setAssetType(assetType.name());
            entity.setAssetId(uniqueIds.get(i));
            entity.setSortOrder(i);
            versionAssetMapper.insert(entity);
        }
    }

    /**
     * 从 JSON 对象字符串提取布尔配置值。
     *
     * @param json     JSON 对象字符串
     * @param key      配置键名
     * @param fallback 缺失或解析失败时的默认布尔值
     * @return 提取到的布尔配置值
     */
    @SuppressWarnings("unchecked")
    private boolean extractBool(String json, String key, boolean fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, Map.class);
            Object val = map.get(key);
            return val instanceof Boolean b ? b : fallback;
        } catch (Exception ex) {
            log.debug("解析配置布尔值失败: key={}, reason={}", key, ex.getMessage());
            return fallback;
        }
    }

    /**
     * 从 JSON 对象字符串提取可选浮点配置值。
     *
     * @param json JSON 对象字符串
     * @param key  配置键名
     * @return 提取到的双精度浮点值，缺失或解析失败时返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    private Double extractOptionalDouble(String json, String key) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, Map.class);
            Object val = map.get(key);
            if (val instanceof Number n) {
                return n.doubleValue();
            }
            return val != null ? Double.parseDouble(String.valueOf(val).trim()) : null;
        } catch (Exception ex) {
            log.debug("解析配置浮点值失败: key={}, reason={}", key, ex.getMessage());
            return null;
        }
    }

    /**
     * 从 JSON 对象字符串提取可选整数配置值。
     *
     * @param json JSON 对象字符串
     * @param key  配置键名
     * @return 提取到的整数值，缺失或解析失败时返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    private Integer extractOptionalInt(String json, String key) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, Map.class);
            Object val = map.get(key);
            if (val instanceof Number n) {
                return n.intValue();
            }
            return val != null ? Integer.parseInt(String.valueOf(val).trim()) : null;
        } catch (Exception ex) {
            log.debug("解析配置整数值失败: key={}, reason={}", key, ex.getMessage());
            return null;
        }
    }
}
