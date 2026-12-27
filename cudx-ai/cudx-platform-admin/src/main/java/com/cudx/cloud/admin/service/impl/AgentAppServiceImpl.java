package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.constant.AgentAppConstants;
import com.cudx.cloud.admin.entity.AgentAppEntity;
import com.cudx.cloud.admin.entity.AgentAppVersionEntity;
import com.cudx.cloud.admin.entity.RoleAssetGrantEntity;
import com.cudx.cloud.admin.mapper.AgentAppMapper;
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
import com.cudx.cloud.common.exception.BusinessException;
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
import java.util.LinkedHashMap;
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
    private final PromptService promptService;
    private final RoleAssetGrantMapper grantMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造 Agent 应用治理服务实现。
     *
     * @param appMapper     应用主表 Mapper
     * @param versionMapper 应用版本快照 Mapper
     * @param promptService Prompt 工坊业务服务
     * @param grantMapper   统一角色资产授权 Mapper
     * @param objectMapper  JSON 序列化工具
     */
    public AgentAppServiceImpl(AgentAppMapper appMapper,
                               AgentAppVersionMapper versionMapper,
                               PromptService promptService,
                               RoleAssetGrantMapper grantMapper,
                               ObjectMapper objectMapper) {
        this.appMapper = appMapper;
        this.versionMapper = versionMapper;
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
        List<Map<String, Object>> visible = new ArrayList<>();
        Set<String> userRoles = ctx.roles() != null ? Set.copyOf(ctx.roles()) : Set.of();
        for (AgentAppEntity app : apps) {
            if (!canAccessApp(ctx, userRoles, app)) {
                continue;
            }
            AgentAppVersionEntity pub = versionMapper.selectById(app.getPublishedVersionId());
            if (pub == null) {
                continue;
            }
            Map<String, Object> item = toAppSummaryMap(app);
            item.put("openingStatement", pub.getOpeningStatement());
            item.put("suggestedQuestions", parseStringList(pub.getSuggestedQuestions()));
            item.put("modelDefinitionId", pub.getModelDefinitionId());
            item.put("kbIds", parseUuidList(pub.getKbIds()));
            item.put("skillNames", parseStringList(pub.getSkillNames()));
            item.put("toolCodes", parseStringList(pub.getToolIds()));
            item.put("mcpServerIds", parseStringList(pub.getMcpServerIds()));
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
        AgentAppEntity app = requireApp(appId, ctx.tenantId());
        AgentAppVersionEntity draft = findOrCreateDraft(app, ctx.userId());
        List<AgentAppVersionEntity> publishedVersions = versionMapper.selectList(new LambdaQueryWrapper<AgentAppVersionEntity>()
                .eq(AgentAppVersionEntity::getAppId, appId)
                .eq(AgentAppVersionEntity::getTenantId, ctx.tenantId())
                .eq(AgentAppVersionEntity::getDraft, false)
                .orderByDesc(AgentAppVersionEntity::getVersionNo));
        List<Map<String, Object>> versions = publishedVersions.stream().map(this::toVersionMap).toList();
        List<String> grantedRoles = listAssetGrantRoles(AssetType.AGENT.name(), appId.toString());

        Map<String, Object> detail = toAppSummaryMap(app);
        detail.put("draft", toVersionMap(draft));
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
            throw BusinessException.badRequest("Agent 应用编码已存在：" + code);
        }
        UUID appId = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        AgentAppEntity app = new AgentAppEntity();
        app.setId(appId);
        app.setTenantId(ctx.tenantId());
        app.setOrgId(ctx.activeOrgUuid());
        app.setAppCode(code);
        app.setName(cmd.name().trim());
        app.setIcon(cmd.icon() != null && !cmd.icon().isBlank() ? cmd.icon().trim() : "Cpu");
        app.setDescription(cmd.description() != null ? cmd.description().trim() : "");
        app.setMode(AgentMode.parseOrDefault(cmd.mode()).name());
        app.setVisibility(normalizeVisibility(cmd.visibility()));
        app.setStatus(EnableStatus.ACTIVE.name());
        app.setCreatedBy(ctx.userId());
        app.setCreatedAt(now);
        app.setUpdatedAt(now);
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
            throw BusinessException.badRequest("应用名称不能为空");
        }
        AgentAppEntity app = requireApp(appId, ctx.tenantId());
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
        app.setUpdatedAt(OffsetDateTime.now());
        appMapper.updateById(app);
    }

    /** 保存 Agent 应用草稿配置。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("保存 Agent 应用草稿")
    public void saveDraft(UUID appId, SaveDraftCommand cmd) {
        UserContext ctx = requireUser();
        AgentAppEntity app = requireApp(appId, ctx.tenantId());
        AgentAppVersionEntity draft = findOrCreateDraft(app, ctx.userId());
        OffsetDateTime now = OffsetDateTime.now();

        draft.setModelDefinitionId(cmd.modelDefinitionId());
        draft.setPromptVersionId(cmd.promptVersionId());
        draft.setSystemPromptOverride(cmd.systemPromptOverride() != null ? cmd.systemPromptOverride() : "");
        draft.setKbIds(toJson(cmd.kbIds() != null ? cmd.kbIds() : List.of(), "[]"));
        draft.setSkillNames(toJson(cmd.skillNames() != null ? cmd.skillNames() : List.of(), "[]"));
        draft.setToolIds(toJson(cmd.toolCodes() != null ? cmd.toolCodes() : List.of(), "[]"));
        draft.setMcpServerIds(toJson(cmd.mcpServerIds() != null ? cmd.mcpServerIds() : List.of(), "[]"));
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
        draft.setUpdatedAt(now);
        versionMapper.updateById(draft);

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
        AgentAppEntity app = requireApp(appId, ctx.tenantId());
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
        snapshot.setToolIds(draft.getToolIds());
        snapshot.setMcpServerIds(draft.getMcpServerIds());
        snapshot.setSkillNames(draft.getSkillNames());
        snapshot.setKbIds(draft.getKbIds());
        snapshot.setMemoryConfig(draft.getMemoryConfig());
        snapshot.setGuardrailConfig(draft.getGuardrailConfig());
        snapshot.setGraphDsl(draft.getGraphDsl());
        snapshot.setOpeningStatement(draft.getOpeningStatement());
        snapshot.setSuggestedQuestions(draft.getSuggestedQuestions());
        snapshot.setPublishedAt(now);
        snapshot.setCreatedBy(ctx.userId());
        snapshot.setCreatedAt(now);
        snapshot.setUpdatedAt(now);
        versionMapper.insert(snapshot);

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
        requireApp(appId, ctx.tenantId());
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
            entity.setGrantedBy(ctx.userId());
            entity.setCreatedAt(now);
            grantMapper.insert(entity);
        }
    }

    /** 内部接口：按租户与应用 ID 解析运行期配置快照（支持草稿调试，并校验调用用户访问权限）。 */
    @Override
    public AgentAppRuntimeConfig resolveRuntimeConfig(UUID appId, String tenantId, boolean useDraft) {
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.badRequest("租户标识不能为空");
        }
        AgentAppEntity app = requireApp(appId, tenantId.trim());
        assertCallerCanAccessApp(app, useDraft);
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
            throw BusinessException.notFound("该 Agent 应用尚未发布可用版本");
        }
        return toRuntimeConfig(app, version);
    }

    /** 内部接口：按租户与应用编码解析已发布版本的运行期配置快照（存在用户上下文时校验访问权限）。 */
    @Override
    public AgentAppRuntimeConfig resolveRuntimeConfigByCode(String appCode, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.badRequest("租户标识不能为空");
        }
        if (appCode == null || appCode.isBlank()) {
            throw BusinessException.badRequest("应用编码不能为空");
        }
        AgentAppEntity app = appMapper.selectOne(new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getTenantId, tenantId.trim())
                .eq(AgentAppEntity::getAppCode, appCode.trim()));
        if (app == null) {
            throw BusinessException.notFound("Agent 应用不存在：" + appCode);
        }
        assertCallerCanAccessApp(app, false);
        if (app.getPublishedVersionId() == null) {
            throw BusinessException.notFound("该 Agent 应用尚未发布可用版本：" + appCode);
        }
        AgentAppVersionEntity pub = versionMapper.selectById(app.getPublishedVersionId());
        if (pub == null) {
            throw BusinessException.notFound("Agent 应用已发布版本不存在：" + appCode);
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
            throw BusinessException.forbidden("无权跨租户访问该 Agent 应用");
        }
        Set<String> userRoles = ctx.roles() != null ? ctx.roles() : Set.of();
        if (!canAccessApp(ctx, userRoles, app)) {
            throw BusinessException.forbidden("无权访问该 Agent 应用");
        }
        if (useDraft && !ctx.admin() && !Objects.equals(ctx.userId(), app.getCreatedBy())
                && !ctx.hasAnyPermission("agent:app:manage", "agent:app:edit", "ai:app:manage")) {
            throw BusinessException.forbidden("无权调试该 Agent 应用的草稿版本");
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
        List<AgentAppRuntimeConfig> out = new ArrayList<>();
        for (AgentAppEntity app : apps) {
            AgentAppVersionEntity pub = versionMapper.selectById(app.getPublishedVersionId());
            if (pub != null) {
                out.add(toRuntimeConfig(app, pub));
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

    /** 将应用与版本快照合并为运行期配置（合并绑定的 Prompt 模板正文、用户模板、模型参数与业务工具）。 */
    private AgentAppRuntimeConfig toRuntimeConfig(AgentAppEntity app, AgentAppVersionEntity v) {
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
                parseUuidList(v.getKbIds()),
                parseStringList(v.getSkillNames()),
                parseStringList(v.getToolIds()),
                parseStringList(v.getMcpServerIds()),
                extractBool(v.getMemoryConfig(), "enabled", true),
                extractBool(v.getGuardrailConfig(), "webSearchEnabled", false),
                v.getOpeningStatement() != null ? v.getOpeningStatement() : "",
                parseStringList(v.getSuggestedQuestions()),
                contextMaxMessages,
                contextMaxChars
        );
    }

    /** 校验当前用户是否对指定应用具备工作台访问权限。 */
    private boolean canAccessApp(UserContext ctx, Set<String> userRoles, AgentAppEntity app) {
        if (ctx.admin() || Objects.equals(ctx.userId(), app.getCreatedBy())) {
            return true;
        }
        // 若该应用配置了角色白名单，则优先按白名单校验
        List<String> grantedRoles = grantMapper.selectList(new LambdaQueryWrapper<RoleAssetGrantEntity>()
                        .eq(RoleAssetGrantEntity::getTenantId, ctx.tenantId())
                        .eq(RoleAssetGrantEntity::getAssetType, AssetType.AGENT.name())
                        .eq(RoleAssetGrantEntity::getAssetId, app.getId().toString()))
                .stream().map(RoleAssetGrantEntity::getRoleCode).toList();
        if (!grantedRoles.isEmpty()) {
            return grantedRoles.stream().anyMatch(userRoles::contains);
        }
        if (VisibilityScope.PRIVATE.matches(app.getVisibility())) {
            return false;
        }
        if (VisibilityScope.ORG.matches(app.getVisibility()) && app.getOrgId() != null) {
            return ctx.canAccessAllOrgs() || ctx.allowedOrgUuids().contains(app.getOrgId());
        }
        return true;
    }

    /** 查询或自动补建应用的草稿版本。 */
    private AgentAppVersionEntity findOrCreateDraft(AgentAppEntity app, String userId) {
        AgentAppVersionEntity draft = versionMapper.selectOne(new LambdaQueryWrapper<AgentAppVersionEntity>()
                .eq(AgentAppVersionEntity::getAppId, app.getId())
                .eq(AgentAppVersionEntity::getTenantId, app.getTenantId())
                .eq(AgentAppVersionEntity::getDraft, true));
        return draft != null ? draft : createEmptyDraft(app, userId);
    }

    /** 为应用初始化默认草稿记录。 */
    private AgentAppVersionEntity createEmptyDraft(AgentAppEntity app, String userId) {
        OffsetDateTime now = OffsetDateTime.now();
        AgentAppVersionEntity draft = new AgentAppVersionEntity();
        draft.setId(UuidV7Util.nextId());
        draft.setTenantId(app.getTenantId());
        draft.setAppId(app.getId());
        draft.setVersionNo(AgentAppConstants.DRAFT_VERSION_NO);
        draft.setDraft(true);
        draft.setSystemPromptOverride("你是一名专业的企业智能助手，请基于企业知识库与授权能力严谨作答。");
        draft.setToolIds("[]");
        draft.setMcpServerIds("[]");
        draft.setSkillNames("[]");
        draft.setKbIds("[]");
        draft.setMemoryConfig("{\"enabled\":true,\"rollingSummary\":true,\"longTermMemory\":true}");
        draft.setGuardrailConfig("{\"webSearchEnabled\":false}");
        draft.setGraphDsl("{}");
        draft.setOpeningStatement("你好！我是" + app.getName() + "，请问有什么可以帮你？");
        draft.setSuggestedQuestions("[]");
        draft.setCreatedBy(userId);
        draft.setCreatedAt(now);
        draft.setUpdatedAt(now);
        versionMapper.insert(draft);
        return draft;
    }

    /** 将应用主实体映射为前端列表摘要。 */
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

    /** 将应用版本实体映射为前端详情对象。 */
    private Map<String, Object> toVersionMap(AgentAppVersionEntity v) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", v.getId());
        item.put("appId", v.getAppId());
        item.put("versionNo", v.getVersionNo());
        item.put("isDraft", Boolean.TRUE.equals(v.getDraft()));
        item.put("modelDefinitionId", v.getModelDefinitionId());
        item.put("promptVersionId", v.getPromptVersionId());
        item.put("systemPromptOverride", v.getSystemPromptOverride());
        item.put("kbIds", parseUuidList(v.getKbIds()));
        item.put("skillNames", parseStringList(v.getSkillNames()));
        item.put("toolCodes", parseStringList(v.getToolIds()));
        item.put("mcpServerIds", parseStringList(v.getMcpServerIds()));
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

    /** 校验创建应用命令参数。 */
    private void validateAppCommand(SaveAppCommand cmd) {
        if (cmd == null || cmd.appCode() == null || cmd.appCode().isBlank()) {
            throw BusinessException.badRequest("应用编码不能为空");
        }
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw BusinessException.badRequest("应用名称不能为空");
        }
    }

    /** 按租户查询并校验应用存在性。 */
    private AgentAppEntity requireApp(UUID appId, String tenantId) {
        AgentAppEntity app = appMapper.selectOne(new LambdaQueryWrapper<AgentAppEntity>()
                .eq(AgentAppEntity::getId, appId)
                .eq(AgentAppEntity::getTenantId, tenantId));
        if (app == null) {
            throw BusinessException.notFound("Agent 应用不存在或无权操作");
        }
        return app;
    }

    /** 获取当前已认证用户上下文。 */
    private UserContext requireUser() {
        UserContextHolder.requireTenantId();
        return UserContextHolder.requireUser();
    }

    /** 规范化可见性枚举。 */
    private String normalizeVisibility(String visibility) {
        return VisibilityScope.parseOrDefault(visibility, VisibilityScope.TENANT).name();
    }

    /** 序列化对象为 JSON 字符串。 */
    private String toJson(Object obj, String fallback) {
        return JsonSupport.toJson(objectMapper, obj, fallback);
    }

    /** 解析字符串列表 JSON。 */
    private List<String> parseStringList(String json) {
        return JsonSupport.readStringList(objectMapper, json);
    }

    /** 解析 UUID 列表 JSON。 */
    @SuppressWarnings("unchecked")
    private List<UUID> parseUuidList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<?> raw = objectMapper.readValue(json, List.class);
            List<UUID> out = new ArrayList<>();
            for (Object o : raw) {
                if (o != null && !o.toString().isBlank()) {
                    out.add(UUID.fromString(o.toString()));
                }
            }
            return out;
        } catch (Exception ex) {
            log.debug("解析 UUID 列表 JSON 失败: {}", ex.getMessage());
            return List.of();
        }
    }

    /** 从 JSON 对象字符串提取布尔配置值。 */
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

    /** 从 JSON 对象字符串提取可选浮点配置值。 */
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

    /** 从 JSON 对象字符串提取可选整数配置值。 */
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
