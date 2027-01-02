package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeRequestBuilder;
import com.cudx.cloud.api.workflow.enums.WorkflowDefinitionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowDefinitionCategory;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.dto.PublishDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveGraphRequest;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.WorkflowGraphValidator;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.service.WorkflowDefinitionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 流程定义与版本发布服务实现。
 */
@Slf4j
@Service
public class WorkflowDefinitionServiceImpl implements WorkflowDefinitionService {

    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=" + PgJsonbStringTypeHandler.class.getName();

    private static final String DEFAULT_GRAPH_JSON = """
            {
              "nodes": [
                {"id": "start_1", "type": "START", "label": "开始", "position": {"x": 100, "y": 180}, "config": {}},
                {"id": "end_1", "type": "END", "label": "结束", "position": {"x": 520, "y": 180}, "config": {}}
              ],
              "edges": [
                {"id": "e_init", "source": "start_1", "target": "end_1"}
              ]
            }
            """;

    private static final String DEFAULT_FORM_JSON = """
            [
              {"field": "summary", "label": "申请说明", "type": "textarea", "required": true, "placeholder": "请输入申请详情"}
            ]
            """;

    private final WfDefinitionMapper definitionMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowFormService workflowFormService;

    /**
     * 兼容 3 参构造方法（用于既有单元测试）。
     *
     * @param definitionMapper 流程定义数据访问器
     * @param versionMapper    流程定义版本数据访问器
     * @param workflowEngine   流程执行引擎
     */
    public WorkflowDefinitionServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowEngine workflowEngine
    ) {
        this(definitionMapper, versionMapper, workflowEngine, new WorkflowFormService(new ObjectMapper()));
    }

    /**
     * 完整构造方法，注入流程定义/版本数据访问器、流程执行引擎与表单校验服务。
     *
     * @param definitionMapper    流程定义数据访问器
     * @param versionMapper       流程定义版本数据访问器
     * @param workflowEngine      流程执行引擎
     * @param workflowFormService 流程表单解析与校验服务
     */
    @Autowired
    public WorkflowDefinitionServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService
    ) {
        this.definitionMapper = definitionMapper;
        this.versionMapper = versionMapper;
        this.workflowEngine = workflowEngine;
        this.workflowFormService = workflowFormService;
    }

    @Override
    public PageResult<WfDefinitionEntity> pageDefinitions(String tenantId, WorkflowPageQuery query) {
        String effectiveTenant = normalizeTenant(tenantId);
        LambdaQueryWrapper<WfDefinitionEntity> wrapper = new LambdaQueryWrapper<WfDefinitionEntity>()
                .eq(WfDefinitionEntity::getTenantId, effectiveTenant)
                .eq(WfDefinitionEntity::getDeleted, false)
                .orderByDesc(WfDefinitionEntity::getUpdatedAt);
        UserContext currentUser = UserContextHolder.get();
        DataScopeHelper.apply(wrapper, currentUser, WfDefinitionEntity::getOrgId, WfDefinitionEntity::getCreatedBy);

        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(WfDefinitionEntity::getFlowCode, kw)
                    .or()
                    .like(WfDefinitionEntity::getFlowName, kw));
        }
        if (query.status() != null && !query.status().isBlank()) {
            wrapper.eq(WfDefinitionEntity::getStatus, query.status().trim().toUpperCase(Locale.ROOT));
        }

        Page<WfDefinitionEntity> page = definitionMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    public List<WfDefinitionEntity> listPublished(String tenantId) {
        return definitionMapper.selectList(
                new LambdaQueryWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getTenantId, normalizeTenant(tenantId))
                        .eq(WfDefinitionEntity::getDeleted, false)
                        .eq(WfDefinitionEntity::getStatus, WorkflowDefinitionStatus.PUBLISHED.name())
                        .orderByDesc(WfDefinitionEntity::getUpdatedAt)
        );
    }

    @Override
    public WfDefinitionEntity getById(String tenantId, UUID id) {
        return getByIdInternal(tenantId, id, UserContextHolder.get());
    }

    /**
     * 按租户与主键查询未删除的流程定义，并校验当前用户的数据范围访问权限。
     *
     * @param tenantId    租户 ID
     * @param id          流程定义 ID
     * @param currentUser 当前登录用户上下文
     * @return 流程定义实体
     */
    private WfDefinitionEntity getByIdInternal(String tenantId, UUID id, UserContext currentUser) {
        WfDefinitionEntity entity = definitionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getTenantId, normalizeTenant(tenantId))
                        .eq(WfDefinitionEntity::getId, id)
                        .eq(WfDefinitionEntity::getDeleted, false)
        );
        if (entity == null) {
            // 流程定义不存在
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(currentUser, entity.getOrgId(), entity.getCreatedBy());
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新增流程定义")
    public WfDefinitionEntity create(UserContext user, SaveDefinitionRequest req) {
        if (req == null || req.flowCode() == null || req.flowCode().isBlank()) {
            // 流程编码不能为空
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_CODE_REQUIRED);
        }
        if (req.flowName() == null || req.flowName().isBlank()) {
            // 流程名称不能为空
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_NAME_REQUIRED);
        }
        String tenantId = normalizeTenant(user.tenantId());
        String flowCode = req.flowCode().trim();
        if (!flowCode.matches("^[a-zA-Z0-9_-]{2,100}$")) {
            // 流程编码仅支持字母、数字、下划线或短横线
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_CODE_INVALID);
        }

        Long dup = definitionMapper.selectCount(
                new LambdaQueryWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getTenantId, tenantId)
                        .eq(WfDefinitionEntity::getFlowCode, flowCode)
                        .eq(WfDefinitionEntity::getDeleted, false)
        );
        if (dup != null && dup > 0) {
            // 流程编码已存在: {0}
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_CODE_EXISTS, flowCode);
        }

        OffsetDateTime now = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
        WfDefinitionEntity entity = new WfDefinitionEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setOrgId(user.activeOrgUuid());
        entity.setCostOrgId(req.costOrgId());
        entity.setFlowCode(flowCode);
        entity.setFlowName(req.flowName().trim());
        entity.setCategory(normalizeCategory(req.category()));
        entity.setIcon(req.icon() != null && !req.icon().isBlank() ? req.icon().trim() : "Share");
        entity.setDescription(req.description() != null ? req.description().trim() : "");
        entity.setCurrentVersion(0);
        entity.setDraftGraph(DEFAULT_GRAPH_JSON);
        entity.setDraftForm(DEFAULT_FORM_JSON);
        entity.setStatus(WorkflowDefinitionStatus.DRAFT.name());
        entity.setDeleted(false);
        definitionMapper.insert(entity);
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("更新流程定义信息")
    public WfDefinitionEntity update(UserContext user, UUID id, SaveDefinitionRequest req) {
        WfDefinitionEntity existing = requireManageableDefinition(user, id);
        if (req == null || req.flowName() == null || req.flowName().isBlank()) {
            // 流程名称不能为空
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_NAME_REQUIRED);
        }
        String flowName = req.flowName().trim();
        String category = normalizeCategory(req.category());
        String description = req.description() != null ? req.description().trim() : "";
        OffsetDateTime now = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);

        String operatorId = resolveOperatorId(user);
        LambdaUpdateWrapper<WfDefinitionEntity> updateWrapper = new LambdaUpdateWrapper<WfDefinitionEntity>()
                .eq(WfDefinitionEntity::getId, existing.getId())
                .eq(WfDefinitionEntity::getTenantId, existing.getTenantId())
                .set(WfDefinitionEntity::getFlowName, flowName)
                .set(WfDefinitionEntity::getCategory, category)
                .set(WfDefinitionEntity::getDescription, description)
                .set(WfDefinitionEntity::getCostOrgId, req.costOrgId())
                .set(WfDefinitionEntity::getUpdatedBy, operatorId)
                .set(WfDefinitionEntity::getUpdatedAt, now);
        existing.setFlowName(flowName);
        existing.setCategory(category);
        if (req.icon() != null && !req.icon().isBlank()) {
            String icon = req.icon().trim();
            existing.setIcon(icon);
            updateWrapper.set(WfDefinitionEntity::getIcon, icon);
        }
        existing.setDescription(description);
        existing.setCostOrgId(req.costOrgId());
        existing.setUpdatedBy(operatorId);
        existing.setUpdatedAt(now);
        definitionMapper.update(updateWrapper);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("更新流程定义信息")
    public WfDefinitionEntity saveGraph(UserContext user, UUID id, SaveGraphRequest req) {
        WfDefinitionEntity existing = requireManageableDefinition(user, id);
        if (req == null || req.draftGraph() == null || req.draftGraph().isBlank()) {
            // 流程画布数据不能为空
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_REQUIRED);
        }
        if (req.expectedUpdatedAt() != null && !isSameRevision(existing.getUpdatedAt(), req.expectedUpdatedAt())) {
            // 流程草稿已被其他成员更新，请刷新设计器核对最新内容后再保存或发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_DRAFT_CONFLICT);
        }
        validateGraph(req.draftGraph());
        OffsetDateTime previousUpdatedAt = existing.getUpdatedAt();
        OffsetDateTime now = nextRevisionTimestamp(previousUpdatedAt);
        String operatorId = resolveOperatorId(user);
        // 严禁全实体 updateById 回写，防止并发保存草稿将发布态 status 与 current_version 覆写回旧值
        LambdaUpdateWrapper<WfDefinitionEntity> updateWrapper = new LambdaUpdateWrapper<WfDefinitionEntity>()
                .eq(WfDefinitionEntity::getId, existing.getId())
                .eq(WfDefinitionEntity::getTenantId, existing.getTenantId())
                .set(WfDefinitionEntity::getDraftGraph, req.draftGraph(), JSONB_TYPE_HANDLER_MAPPING)
                .set(WfDefinitionEntity::getUpdatedBy, operatorId)
                .set(WfDefinitionEntity::getUpdatedAt, now);
        if (previousUpdatedAt != null) {
            updateWrapper.eq(WfDefinitionEntity::getUpdatedAt, previousUpdatedAt);
        }
        existing.setDraftGraph(req.draftGraph());
        if (req.draftForm() != null && !req.draftForm().isBlank()) {
            existing.setDraftForm(req.draftForm());
            updateWrapper.set(WfDefinitionEntity::getDraftForm, req.draftForm(), JSONB_TYPE_HANDLER_MAPPING);
        }
        int updatedRows = definitionMapper.update(updateWrapper);
        if (updatedRows == 0) {
            // 流程草稿已被其他成员更新，请刷新设计器核对最新内容后再保存或发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_DRAFT_CONFLICT);
        }
        existing.setUpdatedBy(operatorId);
        existing.setUpdatedAt(now);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("发布流程新版本")
    public WfDefinitionEntity publish(UserContext user, UUID id, PublishDefinitionRequest req) {
        WfDefinitionEntity existing = requireManageableDefinition(user, id);
        OffsetDateTime expectedUpdatedAt = req != null ? req.expectedUpdatedAt() : null;
        if (expectedUpdatedAt != null && !isSameRevision(existing.getUpdatedAt(), expectedUpdatedAt)) {
            // 流程草稿已被其他成员更新，请刷新设计器核对最新内容后再保存或发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_DRAFT_CONFLICT);
        }
        validateGraphForPublish(existing.getDraftGraph(), existing.getDraftForm());

        int nextVersion = (existing.getCurrentVersion() != null ? existing.getCurrentVersion() : 0) + 1;
        OffsetDateTime previousUpdatedAt = existing.getUpdatedAt();
        OffsetDateTime now = nextRevisionTimestamp(previousUpdatedAt);

        WfDefinitionVersionEntity snapshot = new WfDefinitionVersionEntity();
        snapshot.setId(UuidV7Util.nextId());
        snapshot.setTenantId(existing.getTenantId());
        snapshot.setDefinitionId(existing.getId());
        snapshot.setVersion(nextVersion);
        snapshot.setGraphJson(existing.getDraftGraph());
        snapshot.setFormSchema(existing.getDraftForm() != null ? existing.getDraftForm() : "[]");
        snapshot.setPublishedBy(user.username());
        snapshot.setPublishedAt(now);
        versionMapper.insert(snapshot);

        String operatorId = resolveOperatorId(user);
        LambdaUpdateWrapper<WfDefinitionEntity> updateWrapper = new LambdaUpdateWrapper<WfDefinitionEntity>()
                .eq(WfDefinitionEntity::getId, existing.getId())
                .eq(WfDefinitionEntity::getTenantId, existing.getTenantId())
                .set(WfDefinitionEntity::getCurrentVersion, nextVersion)
                .set(WfDefinitionEntity::getStatus, WorkflowDefinitionStatus.PUBLISHED.name())
                .set(WfDefinitionEntity::getUpdatedBy, operatorId)
                .set(WfDefinitionEntity::getUpdatedAt, now);
        if (previousUpdatedAt != null) {
            updateWrapper.eq(WfDefinitionEntity::getUpdatedAt, previousUpdatedAt);
        }
        int updatedRows = definitionMapper.update(updateWrapper);
        if (updatedRows == 0) {
            // 流程草稿已被其他成员更新，请刷新设计器核对最新内容后再保存或发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_DRAFT_CONFLICT);
        }
        existing.setCurrentVersion(nextVersion);
        existing.setStatus(WorkflowDefinitionStatus.PUBLISHED.name());
        existing.setUpdatedBy(operatorId);
        existing.setUpdatedAt(now);
        return existing;
    }

    /**
     * 生成与 PostgreSQL {@code TIMESTAMPTZ} 微秒精度对齐且严格单调递增的草稿修订时间戳，
     * 避免同微秒内连续保存产生相同修订戳导致乐观锁漏检。
     *
     * @param previousUpdatedAt 上一次记录的更新时间（可为 null）
     * @return 单调递增的微秒级时间戳
     */
    private OffsetDateTime nextRevisionTimestamp(OffsetDateTime previousUpdatedAt) {
        OffsetDateTime now = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
        if (previousUpdatedAt != null) {
            Instant prevInstant = previousUpdatedAt.toInstant().truncatedTo(ChronoUnit.MICROS);
            if (!now.toInstant().isAfter(prevInstant)) {
                return previousUpdatedAt.truncatedTo(ChronoUnit.MICROS).plus(1, ChronoUnit.MICROS);
            }
        }
        return now;
    }

    /**
     * 比较数据库草稿修订时间与调用方期望的修订时间是否一致（统一截断到微秒按 Instant 比较，消除时区偏移格式差异）。
     *
     * @param actual   数据库当前记录的更新时间
     * @param expected 调用方携带的期望更新时间
     * @return 一致返回 {@code true}
     */
    private boolean isSameRevision(OffsetDateTime actual, OffsetDateTime expected) {
        if (actual == null || expected == null) {
            return false;
        }
        return actual.toInstant().truncatedTo(ChronoUnit.MICROS)
                .equals(expected.toInstant().truncatedTo(ChronoUnit.MICROS));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("更新流程定义信息")
    public WfDefinitionEntity toggleStatus(UserContext user, UUID id, String status) {
        WfDefinitionEntity existing = requireManageableDefinition(user, id);
        String target = status != null ? status.trim().toUpperCase(Locale.ROOT) : "";
        if (!WorkflowDefinitionStatus.PUBLISHED.name().equals(target)
                && !WorkflowDefinitionStatus.DISABLED.name().equals(target)) {
            // 仅支持切换为 PUBLISHED 或 DISABLED 状态
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_STATUS_UNSUPPORTED);
        }
        if (WorkflowDefinitionStatus.PUBLISHED.name().equals(target)
                && (existing.getCurrentVersion() == null || existing.getCurrentVersion() <= 0)) {
            // 流程尚未发布过任何版本，请先点击发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_NOT_PUBLISHED);
        }
        OffsetDateTime now = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
        String operatorId = resolveOperatorId(user);
        existing.setStatus(target);
        existing.setUpdatedBy(operatorId);
        existing.setUpdatedAt(now);
        definitionMapper.update(
                new LambdaUpdateWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getId, existing.getId())
                        .eq(WfDefinitionEntity::getTenantId, existing.getTenantId())
                        .set(WfDefinitionEntity::getStatus, target)
                        .set(WfDefinitionEntity::getUpdatedBy, operatorId)
                        .set(WfDefinitionEntity::getUpdatedAt, now)
        );
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除流程定义", snapshot = true)
    public void delete(UserContext user, UUID id) {
        WfDefinitionEntity existing = requireManageableDefinition(user, id);
        definitionMapper.update(
                new LambdaUpdateWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getId, existing.getId())
                        .set(WfDefinitionEntity::getDeleted, true)
                        .set(WfDefinitionEntity::getUpdatedBy, user.username())
                        .set(WfDefinitionEntity::getUpdatedAt, OffsetDateTime.now())
        );
    }

    /**
     * 校验并返回当前用户具备管理权限的流程定义。
     *
     * @param user 当前登录用户上下文
     * @param id   流程定义 ID
     * @return 可管理的流程定义实体
     */
    private WfDefinitionEntity requireManageableDefinition(UserContext user, UUID id) {
        return getByIdInternal(user != null ? user.tenantId() : null, id, user);
    }

    /**
     * 解析流程画布 JSON 并执行基础结构校验。
     *
     * @param graphJson 流程画布 JSON 字符串
     * @return 解析后的流程定义图模型
     */
    private WorkflowGraph validateGraph(String graphJson) {
        WorkflowGraph graph;
        try {
            graph = workflowEngine.parseGraph(graphJson);
        } catch (Exception ex) {
            // 流程画布 JSON 格式不合法: {0}
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_JSON_INVALID, ex.getMessage());
        }
        WorkflowGraphValidator.validateBasic(graph);
        return graph;
    }

    /**
     * 发布版本前的严格图结构与表单规则校验：委托 {@link WorkflowGraphValidator} 与 {@link WorkflowFormService} 作为唯一真相源。
     *
     * @param graphJson  待发布的流程画布 JSON 字符串
     * @param formSchema 待发布的表单 Schema JSON 字符串
     */
    private void validateGraphForPublish(String graphJson, String formSchema) {
        WorkflowGraph graph = validateGraph(graphJson);
        WorkflowGraphValidator.validateForPublish(graph);
        workflowFormService.validateAutoApproveRequiredFields(graph, formSchema);
        workflowFormService.validateFormSchemaForPublish(formSchema);
        workflowFormService.validateConditionFieldReferencesForPublish(graph, formSchema);
    }

    @Override
    public List<WorkflowAiNodeContractDTO> listAiNodeContracts(UUID definitionId, Integer version, String tenantId) {
        String safeTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : TenantConstants.DEFAULT_TENANT;
        WfDefinitionVersionEntity ver = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getTenantId, safeTenant)
                        .eq(WfDefinitionVersionEntity::getDefinitionId, definitionId)
                        .eq(WfDefinitionVersionEntity::getVersion, version));
        if (ver == null || ver.getGraphJson() == null || ver.getGraphJson().isBlank()) {
            // 指定工作流发布版本不存在: definitionId={0}, version={1}
            throw BusinessException.of(WorkflowErrorCode.VERSION_NOT_FOUND, definitionId, version);
        }
        WorkflowGraph graph;
        try {
            graph = workflowEngine.parseGraph(ver.getGraphJson());
        } catch (Exception ex) {
            log.warn("解析工作流版本流程图 JSON 失败: definitionId={}, version={}, error={}",
                    definitionId, version, ex.getMessage());
            // 工作流版本流程图解析失败
            throw BusinessException.of(WorkflowErrorCode.VERSION_GRAPH_PARSE_FAILED);
        }
        List<WorkflowAiNodeContractDTO> contracts = new ArrayList<>();
        if (graph != null && graph.nodes() != null) {
            for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
                if (node == null || !WorkflowNodeType.AI_AGENT.name().equalsIgnoreCase(node.type())) {
                    continue;
                }
                contracts.add(WorkflowAiNodeRequestBuilder.fromNodeConfig(
                        node.id(), node.label(), node.safeConfig()));
            }
        }
        return contracts;
    }

    /**
     * 规范化流程分类编码，非法或空值时回退为默认分类。
     *
     * @param raw 原始分类编码
     * @return 规范化后的分类枚举名称
     */
    private String normalizeCategory(String raw) {
        return WorkflowDefinitionCategory.parseOrDefault(raw).name();
    }

    /**
     * 规范化租户标识，为空时回退至默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
    }

    /**
     * 解析当前操作人标识（优先取 userId，其次取 username，兜底返回 system）。
     *
     * @param user 当前登录用户上下文
     * @return 操作人标识
     */
    private String resolveOperatorId(UserContext user) {
        if (user == null) {
            return "system";
        }
        if (user.userId() != null && !user.userId().isBlank()) {
            return user.userId().trim();
        }
        return user.username() != null && !user.username().isBlank() ? user.username().trim() : "system";
    }
}
