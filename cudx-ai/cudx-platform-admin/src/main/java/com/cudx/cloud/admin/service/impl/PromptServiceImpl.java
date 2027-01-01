package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.entity.PromptTemplateEntity;
import com.cudx.cloud.admin.entity.PromptVersionEntity;
import com.cudx.cloud.admin.mapper.PromptTemplateMapper;
import com.cudx.cloud.admin.mapper.PromptVersionMapper;
import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.api.admin.dto.PromptRenderRequest;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.admin.dto.PromptRuntimeConfig;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.enums.EnableStatus;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prompt 工坊与版本治理业务服务实现。
 */
@Service
public class PromptServiceImpl implements PromptService {

    private static final Logger log = LoggerFactory.getLogger(PromptServiceImpl.class);
    /** 安全变量匹配正则（长度受限、无嵌套量词，防止 ReDoS） */
    private static final Pattern VAR_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_]{1,64})\\s*\\}\\}");

    private final PromptTemplateMapper templateMapper;
    private final PromptVersionMapper versionMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造 Prompt 工坊业务服务实现。
     *
     * @param templateMapper Prompt 模板 Mapper
     * @param versionMapper  Prompt 版本 Mapper
     * @param objectMapper   JSON 序列化工具
     */
    public PromptServiceImpl(PromptTemplateMapper templateMapper,
                             PromptVersionMapper versionMapper,
                             ObjectMapper objectMapper) {
        this.templateMapper = templateMapper;
        this.versionMapper = versionMapper;
        this.objectMapper = objectMapper;
    }

    /** 查询当前租户下的全部 Prompt 模板列表。 */
    @Override
    public List<Map<String, Object>> listTemplates(String keyword) {
        UserContext ctx = requireUser();
        LambdaQueryWrapper<PromptTemplateEntity> qw = new LambdaQueryWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getTenantId, ctx.tenantId())
                .orderByDesc(PromptTemplateEntity::getUpdatedAt);
        DataScopeHelper.apply(qw, ctx, PromptTemplateEntity::getOrgId, PromptTemplateEntity::getCreatedBy);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            qw.and(w -> w.like(PromptTemplateEntity::getName, kw)
                    .or().like(PromptTemplateEntity::getCode, kw)
                    .or().like(PromptTemplateEntity::getDescription, kw));
        }
        List<PromptTemplateEntity> templates = templateMapper.selectList(qw);
        List<Map<String, Object>> result = new ArrayList<>(templates.size());
        for (PromptTemplateEntity t : templates) {
            PromptVersionEntity published = findPublishedVersion(t);
            Long versionCount = versionMapper.selectCount(new LambdaQueryWrapper<PromptVersionEntity>()
                    .eq(PromptVersionEntity::getTemplateId, t.getId())
                    .eq(PromptVersionEntity::getTenantId, ctx.tenantId()));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", t.getId());
            item.put("code", t.getCode());
            item.put("name", t.getName());
            item.put("category", t.getCategory());
            item.put("description", t.getDescription());
            item.put("publishedVersionId", published != null ? published.getId() : null);
            item.put("publishedVersionNo", published != null ? published.getVersionNo() : null);
            item.put("publishedVariables", published != null ? parseJsonList(published.getVariablesSchema()) : List.of());
            item.put("publishedModelParams", published != null ? parseJsonMap(published.getModelParams()) : Map.of());
            item.put("versionCount", versionCount != null ? versionCount : 0L);
            item.put("status", t.getStatus());
            item.put("createdBy", t.getCreatedBy());
            item.put("createdAt", t.getCreatedAt());
            item.put("updatedAt", t.getUpdatedAt());
            result.add(item);
        }
        return result;
    }

    /** 创建 Prompt 模板并初始化 v1 版本。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新建 Prompt 模板")
    public UUID createTemplate(SaveTemplateCommand cmd) {
        UserContext ctx = requireUser();
        validateTemplateCommand(cmd);
        String code = cmd.code().trim();
        Long dup = templateMapper.selectCount(new LambdaQueryWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getTenantId, ctx.tenantId())
                .eq(PromptTemplateEntity::getCode, code));
        if (dup != null && dup > 0) {
            // Prompt 模板编码已存在：{0}
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_CODE_EXISTS, code);
        }
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        PromptTemplateEntity entity = new PromptTemplateEntity();
        entity.setId(id);
        entity.setTenantId(ctx.tenantId());
        entity.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        entity.setCode(code);
        entity.setName(cmd.name().trim());
        entity.setCategory(normalizeCategory(cmd.category()));
        entity.setDescription(cmd.description() != null ? cmd.description().trim() : "");
        entity.setStatus(EnableStatus.ACTIVE.name());
        templateMapper.insert(entity);

        // 初始化一个初始 v1 模板版本
        UUID v1Id = UuidV7Util.nextId();
        PromptVersionEntity v1 = new PromptVersionEntity();
        v1.setId(v1Id);
        v1.setTenantId(ctx.tenantId());
        v1.setTemplateId(id);
        v1.setVersionNo(1);
        v1.setSystemPrompt("你是一名专业、严谨的企业智能助手，请基于事实与企业规范清晰作答。");
        v1.setUserPromptTemplate("");
        v1.setVariablesSchema("[]");
        v1.setModelParams("{}");
        v1.setChangeLog("初始化 v1 版本");
        v1.setPublishedAt(now);
        versionMapper.insert(v1);

        templateMapper.update(new LambdaUpdateWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getId, id)
                .eq(PromptTemplateEntity::getTenantId, ctx.tenantId())
                .set(PromptTemplateEntity::getPublishedVersionId, v1Id));
        return id;
    }

    /** 编辑 Prompt 模板基础信息。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "编辑 Prompt 模板", snapshot = true)
    public void updateTemplate(UUID templateId, SaveTemplateCommand cmd) {
        UserContext ctx = requireUser();
        validateTemplateCommand(cmd);
        requireTemplate(templateId, ctx.tenantId(), true);
        // 编辑只影响基础信息，发布指针由版本操作独立维护。
        templateMapper.update(new LambdaUpdateWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getId, templateId)
                .eq(PromptTemplateEntity::getTenantId, ctx.tenantId())
                .set(PromptTemplateEntity::getName, cmd.name().trim())
                .set(PromptTemplateEntity::getCategory, normalizeCategory(cmd.category()))
                .set(PromptTemplateEntity::getDescription, cmd.description() != null ? cmd.description().trim() : "")
                .set(PromptTemplateEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /** 删除 Prompt 模板及其全部版本。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除 Prompt 模板", snapshot = true)
    public void deleteTemplate(UUID templateId) {
        UserContext ctx = requireUser();
        requireTemplate(templateId, ctx.tenantId(), true);
        versionMapper.delete(new LambdaQueryWrapper<PromptVersionEntity>()
                .eq(PromptVersionEntity::getTemplateId, templateId)
                .eq(PromptVersionEntity::getTenantId, ctx.tenantId()));
        templateMapper.delete(new LambdaQueryWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getId, templateId)
                .eq(PromptTemplateEntity::getTenantId, ctx.tenantId()));
    }

    /** 查询指定模板的全部不可变版本历史。 */
    @Override
    public List<Map<String, Object>> listVersions(UUID templateId) {
        UserContext ctx = requireUser();
        PromptTemplateEntity tpl = requireTemplate(templateId, ctx.tenantId(), false);
        List<PromptVersionEntity> versions = versionMapper.selectList(new LambdaQueryWrapper<PromptVersionEntity>()
                .eq(PromptVersionEntity::getTemplateId, templateId)
                .eq(PromptVersionEntity::getTenantId, ctx.tenantId())
                .orderByDesc(PromptVersionEntity::getVersionNo));
        List<Map<String, Object>> out = new ArrayList<>(versions.size());
        for (PromptVersionEntity v : versions) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", v.getId());
            item.put("templateId", v.getTemplateId());
            item.put("versionNo", v.getVersionNo());
            item.put("systemPrompt", v.getSystemPrompt());
            item.put("userPromptTemplate", v.getUserPromptTemplate());
            item.put("variablesSchema", parseJsonList(v.getVariablesSchema()));
            item.put("modelParams", parseJsonMap(v.getModelParams()));
            item.put("changeLog", v.getChangeLog());
            item.put("isPublished", v.getId().equals(tpl.getPublishedVersionId()));
            item.put("publishedAt", v.getPublishedAt());
            item.put("createdBy", v.getCreatedBy());
            item.put("createdAt", v.getCreatedAt());
            out.add(item);
        }
        return out;
    }

    /** 为指定模板创建新的不可变版本，可选立即发布。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新建 Prompt 版本")
    public UUID createVersion(UUID templateId, CreateVersionCommand cmd) {
        UserContext ctx = requireUser();
        requireTemplate(templateId, ctx.tenantId(), true);
        String sysPrompt = cmd.systemPrompt() != null ? cmd.systemPrompt() : "";
        String userPrompt = cmd.userPromptTemplate() != null ? cmd.userPromptTemplate() : "";
        List<PromptVersionEntity> latestList = versionMapper.selectList(new LambdaQueryWrapper<PromptVersionEntity>()
                .eq(PromptVersionEntity::getTemplateId, templateId)
                .eq(PromptVersionEntity::getTenantId, ctx.tenantId())
                .orderByDesc(PromptVersionEntity::getVersionNo));
        int nextNo = latestList.isEmpty() ? 1 : (latestList.getFirst().getVersionNo() + 1);
        List<String> extractedVars = extractVariables(sysPrompt, userPrompt);
        UUID versionId = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();

        PromptVersionEntity entity = new PromptVersionEntity();
        entity.setId(versionId);
        entity.setTenantId(ctx.tenantId());
        entity.setTemplateId(templateId);
        entity.setVersionNo(nextNo);
        entity.setSystemPrompt(sysPrompt);
        entity.setUserPromptTemplate(userPrompt);
        entity.setVariablesSchema(toJson(extractedVars, "[]"));
        entity.setModelParams(toJson(cmd.modelParams() != null ? cmd.modelParams() : Map.of(), "{}"));
        entity.setChangeLog(cmd.changeLog() != null ? cmd.changeLog().trim() : "版本 v" + nextNo);
        entity.setPublishedAt(cmd.publishImmediately() ? now : null);
        versionMapper.insert(entity);

        LambdaUpdateWrapper<PromptTemplateEntity> uw = new LambdaUpdateWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getId, templateId)
                .eq(PromptTemplateEntity::getTenantId, ctx.tenantId())
                .set(PromptTemplateEntity::getUpdatedAt, now);
        if (cmd.publishImmediately()) {
            uw.set(PromptTemplateEntity::getPublishedVersionId, versionId);
        }
        templateMapper.update(uw);
        return versionId;
    }

    /** 将指定版本设为该模板的当前发布版本（用于发布或回滚）。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "发布/回滚 Prompt 版本", snapshot = true)
    public void publishVersion(UUID templateId, UUID versionId) {
        UserContext ctx = requireUser();
        requireTemplate(templateId, ctx.tenantId(), true);
        PromptVersionEntity version = versionMapper.selectOne(new LambdaQueryWrapper<PromptVersionEntity>()
                .eq(PromptVersionEntity::getId, versionId)
                .eq(PromptVersionEntity::getTemplateId, templateId)
                .eq(PromptVersionEntity::getTenantId, ctx.tenantId()));
        if (version == null) {
            // 目标 Prompt 版本不存在
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_TARGET_VERSION_NOT_FOUND);
        }
        OffsetDateTime now = OffsetDateTime.now();
        versionMapper.update(new LambdaUpdateWrapper<PromptVersionEntity>()
                .eq(PromptVersionEntity::getId, versionId)
                .eq(PromptVersionEntity::getTenantId, ctx.tenantId())
                .eq(PromptVersionEntity::getTemplateId, templateId)
                .set(PromptVersionEntity::getPublishedAt, now));
        templateMapper.update(new LambdaUpdateWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getId, templateId)
                .eq(PromptTemplateEntity::getTenantId, ctx.tenantId())
                .set(PromptTemplateEntity::getPublishedVersionId, versionId)
                .set(PromptTemplateEntity::getUpdatedAt, now));
    }

    /** 在线提取占位符变量并返回渲染预览。 */
    @Override
    public Map<String, Object> renderPreview(String systemPrompt, String userPromptTemplate, Map<String, String> variables) {
        requireUser();
        String sys = systemPrompt != null ? systemPrompt : "";
        String usr = userPromptTemplate != null ? userPromptTemplate : "";
        List<String> vars = extractVariables(sys, usr);
        Map<String, String> safeVars = variables != null ? variables : Map.of();
        return Map.of(
                "variables", vars,
                "renderedSystemPrompt", applyVariables(sys, safeVars),
                "renderedUserPrompt", applyVariables(usr, safeVars)
        );
    }

    /** 内部接口：按租户与模板编码查询当前线上已发布版本配置。 */
    @Override
    public PromptRuntimeConfig getPublishedByCode(String code, String tenantId) {
        String safeTenant = requireTenant(tenantId);
        if (code == null || code.isBlank()) {
            // Prompt 模板编码不能为空
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_CODE_REQUIRED);
        }
        PromptTemplateEntity tpl = templateMapper.selectOne(new LambdaQueryWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getTenantId, safeTenant)
                .eq(PromptTemplateEntity::getCode, code.trim()));
        if (tpl == null) {
            // Prompt 模板不存在：{0}
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_NOT_FOUND_BY_CODE, code);
        }
        if (tpl.getPublishedVersionId() == null) {
            // Prompt 模板尚未发布可用版本：{0}
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_UNPUBLISHED_BY_CODE, code);
        }
        PromptVersionEntity version = findPublishedVersion(tpl);
        if (version == null) {
            // Prompt 已发布版本不存在：{0}
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_PUBLISHED_VERSION_NOT_FOUND, code);
        }
        return toRuntimeConfig(tpl, version);
    }

    /** 内部接口：按租户与版本 ID 查询指定 Prompt 不可变版本配置。 */
    @Override
    public PromptRuntimeConfig getByVersionId(UUID versionId, String tenantId) {
        String safeTenant = requireTenant(tenantId);
        if (versionId == null) {
            // Prompt 版本 ID 不能为空
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_VERSION_ID_REQUIRED);
        }
        PromptVersionEntity version = versionMapper.selectOne(new LambdaQueryWrapper<PromptVersionEntity>()
                .eq(PromptVersionEntity::getId, versionId)
                .eq(PromptVersionEntity::getTenantId, safeTenant));
        if (version == null) {
            // Prompt 版本不存在
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_VERSION_NOT_FOUND);
        }
        PromptTemplateEntity tpl = templateMapper.selectOne(new LambdaQueryWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getId, version.getTemplateId())
                .eq(PromptTemplateEntity::getTenantId, safeTenant));
        if (tpl == null) {
            // 所属 Prompt 模板不存在
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_OWNER_TEMPLATE_NOT_FOUND);
        }
        return toRuntimeConfig(tpl, version);
    }

    /** 内部接口：按模板编码或版本 ID 执行变量渲染并返回最终提示词与模型参数。 */
    @Override
    public PromptRenderResult render(PromptRenderRequest request) {
        if (request == null) {
            // 渲染请求不能为空
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_RENDER_REQUEST_REQUIRED);
        }
        PromptRuntimeConfig cfg = request.versionId() != null
                ? getByVersionId(request.versionId(), request.tenantId())
                : getPublishedByCode(request.promptCode(), request.tenantId());
        Map<String, String> strVars = toStringVariables(request.variables());
        List<String> missing = new ArrayList<>();
        for (String v : cfg.variables()) {
            if (!strVars.containsKey(v)) {
                missing.add(v);
            }
        }
        String renderedSys = applyVariables(cfg.systemPrompt(), strVars);
        String renderedUser = applyVariables(cfg.userPromptTemplate(), strVars);
        return new PromptRenderResult(
                cfg.templateId(),
                cfg.code(),
                cfg.versionId(),
                cfg.versionNo(),
                renderedSys,
                renderedUser,
                cfg.modelParams(),
                missing
        );
    }

    /**
     * 将模板与版本实体封装为内部运行期配置 DTO。
     *
     * @param tpl     Prompt 模板实体
     * @param version Prompt 版本实体
     * @return 内部运行期 Prompt 配置
     */
    private PromptRuntimeConfig toRuntimeConfig(PromptTemplateEntity tpl, PromptVersionEntity version) {
        List<String> vars = parseStringList(version.getVariablesSchema());
        if (vars.isEmpty()) {
            vars = extractVariables(version.getSystemPrompt(), version.getUserPromptTemplate());
        }
        return new PromptRuntimeConfig(
                tpl.getId(),
                tpl.getCode(),
                tpl.getName(),
                version.getId(),
                version.getVersionNo() != null ? version.getVersionNo() : 1,
                version.getSystemPrompt(),
                version.getUserPromptTemplate(),
                vars,
                parseJsonMap(version.getModelParams())
        );
    }

    /**
     * 将通用对象变量映射转为字符串映射供模板替换使用。
     *
     * @param rawVars 原始对象变量映射
     * @return 清洗后的字符串变量映射
     */
    private Map<String, String> toStringVariables(Map<String, Object> rawVars) {
        if (rawVars == null || rawVars.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawVars.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                out.put(entry.getKey().trim(), String.valueOf(entry.getValue()));
            }
        }
        return out;
    }

    /**
     * 校验并返回规范化租户标识。
     *
     * @param tenantId 原始租户标识
     * @return 去除首尾空白后的租户标识
     */
    private String requireTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 租户标识不能为空
            throw BusinessException.of(PlatformAdminErrorCode.TENANT_ID_REQUIRED);
        }
        return tenantId.trim();
    }

    /**
     * 解析 JSON 数组为字符串列表。
     *
     * @param json JSON 数组字符串
     * @return 过滤空白后的字符串列表
     */
    private List<String> parseStringList(String json) {
        List<Object> raw = parseJsonList(json);
        if (raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(raw.size());
        for (Object item : raw) {
            if (item != null && !String.valueOf(item).isBlank()) {
                out.add(String.valueOf(item).trim());
            }
        }
        return out;
    }

    /**
     * 提取文本中所有 {{var}} 占位符名称（去重保序）。
     *
     * @param systemPrompt 系统提示词文本
     * @param userPrompt   用户提示词模板文本
     * @return 去重保序的占位符变量名列表
     */
    private List<String> extractVariables(String systemPrompt, String userPrompt) {
        Set<String> vars = new LinkedHashSet<>();
        collectVars(systemPrompt, vars);
        collectVars(userPrompt, vars);
        return new ArrayList<>(vars);
    }

    /**
     * 扫描单段文本中的变量占位符。
     *
     * @param text 待扫描文本
     * @param out  收集提取结果的变量集合
     */
    private void collectVars(String text, Set<String> out) {
        if (text == null || text.isBlank()) {
            return;
        }
        Matcher m = VAR_PATTERN.matcher(text);
        while (m.find()) {
            out.add(m.group(1));
        }
    }

    /**
     * 将模板中的 {{var}} 替换为对应变量值。
     *
     * @param text      待替换的模板文本
     * @param variables 变量键值映射
     * @return 替换完成后的文本
     */
    private String applyVariables(String text, Map<String, String> variables) {
        if (text == null || text.isEmpty() || variables.isEmpty()) {
            return text != null ? text : "";
        }
        Matcher m = VAR_PATTERN.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String val = variables.get(key);
            m.appendReplacement(sb, Matcher.quoteReplacement(val != null ? val : m.group(0)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 校验模板创建/编辑入参。
     *
     * @param cmd 模板保存命令
     */
    private void validateTemplateCommand(SaveTemplateCommand cmd) {
        if (cmd == null || cmd.code() == null || cmd.code().isBlank()) {
            // 模板编码不能为空
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_TEMPLATE_CODE_REQUIRED);
        }
        if (cmd.name() == null || cmd.name().isBlank()) {
            // 模板名称不能为空
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_TEMPLATE_NAME_REQUIRED);
        }
    }

    /**
     * 校验模板归属和访问范围，写入时持有行锁直至事务结束。
     *
     * @param templateId 模板编号
     * @param tenantId 租户编号
     * @param forUpdate 是否在写事务内锁定模板
     * @return 可访问的模板
     */
    private PromptTemplateEntity requireTemplate(UUID templateId, String tenantId, boolean forUpdate) {
        // 所有写入口先锁模板，再操作版本，防止重复编号、悬空发布指针和孤立版本。
        PromptTemplateEntity entity = templateMapper.selectOne(new LambdaQueryWrapper<PromptTemplateEntity>()
                .eq(PromptTemplateEntity::getId, templateId)
                .eq(PromptTemplateEntity::getTenantId, tenantId)
                .last(forUpdate, "FOR UPDATE"));
        if (entity == null) {
            // Prompt 模板不存在或无权操作
            throw BusinessException.of(PlatformAdminErrorCode.PROMPT_TEMPLATE_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(entity.getOrgId(), entity.getCreatedBy());
        return entity;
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
     * 规范化分类编码。
     *
     * @param category 原始分类名称
     * @return 大写规范化后的分类编码
     */
    private String normalizeCategory(String category) {
        return (category == null || category.isBlank()) ? "GENERAL" : category.trim().toUpperCase();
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
     * 解析 JSON 数组为列表。
     *
     * @param json JSON 数组字符串
     * @return 解析后的对象列表，失败或为空时返回空列表
     */
    @SuppressWarnings("unchecked")
    private List<Object> parseJsonList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            var parsed = objectMapper.readValue(json, List.class);
            return parsed != null ? parsed : List.of();
        } catch (Exception ex) {
            log.debug("解析 Prompt 变量 JSON 失败: {}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * 解析 JSON 对象为 Map。
     *
     * @param json JSON 对象字符串
     * @return 解析后的键值映射，失败或为空时返回空映射
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            var parsed = objectMapper.readValue(json, Map.class);
            return parsed != null ? parsed : Map.of();
        } catch (Exception ex) {
            log.debug("解析 Prompt 模型参数 JSON 失败: {}", ex.getMessage());
            return Map.of();
        }
    }

    /**
     * 只接受当前租户下属于本模板的发布版本。
     * @param template 提示词模板
     * @return 已发布版本，未发布或引用失效时返回空
     */
    private PromptVersionEntity findPublishedVersion(PromptTemplateEntity template) {
        if (template.getPublishedVersionId() == null) {
            return null;
        }
        return versionMapper.selectOne(new LambdaQueryWrapper<PromptVersionEntity>()
                .eq(PromptVersionEntity::getId, template.getPublishedVersionId())
                .eq(PromptVersionEntity::getTemplateId, template.getId())
                .eq(PromptVersionEntity::getTenantId, template.getTenantId()));
    }
}
