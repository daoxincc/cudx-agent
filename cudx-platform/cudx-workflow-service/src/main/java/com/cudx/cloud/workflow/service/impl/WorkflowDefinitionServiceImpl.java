package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.dto.SaveDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveGraphRequest;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.service.WorkflowDefinitionService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 流程定义与版本发布服务实现。
 */
@Service
public class WorkflowDefinitionServiceImpl implements WorkflowDefinitionService {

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

    public WorkflowDefinitionServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowEngine workflowEngine
    ) {
        this.definitionMapper = definitionMapper;
        this.versionMapper = versionMapper;
        this.workflowEngine = workflowEngine;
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
                        .eq(WfDefinitionEntity::getStatus, "PUBLISHED")
                        .orderByDesc(WfDefinitionEntity::getUpdatedAt)
        );
    }

    @Override
    public WfDefinitionEntity getById(String tenantId, UUID id) {
        return getByIdInternal(tenantId, id, UserContextHolder.get());
    }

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

        OffsetDateTime now = OffsetDateTime.now();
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
        entity.setStatus("DRAFT");
        entity.setCreatedBy(user.userId() != null && !user.userId().isBlank() ? user.userId() : user.username());
        entity.setCreatedAt(now);
        entity.setUpdatedBy(user.username());
        entity.setUpdatedAt(now);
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
        existing.setFlowName(req.flowName().trim());
        existing.setCategory(normalizeCategory(req.category()));
        if (req.icon() != null && !req.icon().isBlank()) {
            existing.setIcon(req.icon().trim());
        }
        existing.setDescription(req.description() != null ? req.description().trim() : "");
        existing.setCostOrgId(req.costOrgId());
        existing.setUpdatedBy(user.username());
        existing.setUpdatedAt(OffsetDateTime.now());
        definitionMapper.updateById(existing);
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
        validateGraph(req.draftGraph());
        existing.setDraftGraph(req.draftGraph());
        if (req.draftForm() != null && !req.draftForm().isBlank()) {
            existing.setDraftForm(req.draftForm());
        }
        existing.setUpdatedBy(user.username());
        existing.setUpdatedAt(OffsetDateTime.now());
        definitionMapper.updateById(existing);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("发布流程新版本")
    public WfDefinitionEntity publish(UserContext user, UUID id) {
        WfDefinitionEntity existing = requireManageableDefinition(user, id);
        validateGraph(existing.getDraftGraph());

        int nextVersion = (existing.getCurrentVersion() != null ? existing.getCurrentVersion() : 0) + 1;
        OffsetDateTime now = OffsetDateTime.now();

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

        existing.setCurrentVersion(nextVersion);
        existing.setStatus("PUBLISHED");
        existing.setUpdatedBy(user.username());
        existing.setUpdatedAt(now);
        definitionMapper.updateById(existing);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("更新流程定义信息")
    public WfDefinitionEntity toggleStatus(UserContext user, UUID id, String status) {
        WfDefinitionEntity existing = requireManageableDefinition(user, id);
        String target = status != null ? status.trim().toUpperCase(Locale.ROOT) : "";
        if (!"PUBLISHED".equals(target) && !"DISABLED".equals(target)) {
            // 仅支持切换为 PUBLISHED 或 DISABLED 状态
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_STATUS_UNSUPPORTED);
        }
        if ("PUBLISHED".equals(target) && (existing.getCurrentVersion() == null || existing.getCurrentVersion() <= 0)) {
            // 流程尚未发布过任何版本，请先点击发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_NOT_PUBLISHED);
        }
        existing.setStatus(target);
        existing.setUpdatedBy(user.username());
        existing.setUpdatedAt(OffsetDateTime.now());
        definitionMapper.updateById(existing);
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

    private WfDefinitionEntity requireManageableDefinition(UserContext user, UUID id) {
        return getByIdInternal(user != null ? user.tenantId() : null, id, user);
    }

    private void validateGraph(String graphJson) {
        WorkflowGraph graph;
        try {
            graph = workflowEngine.parseGraph(graphJson);
        } catch (Exception ex) {
            // 流程画布 JSON 格式不合法: {0}
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_JSON_INVALID, ex.getMessage());
        }
        if (graph.nodes() == null || graph.nodes().isEmpty()) {
            // 流程画布至少需要包含一个节点
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_EMPTY_NODES);
        }
        if (graph.findStartNode() == null) {
            // 流程画布必须包含一个开始节点（START）
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_START_NODE_REQUIRED);
        }
    }

    private String normalizeCategory(String raw) {
        if (raw == null || raw.isBlank()) {
            return "APPROVAL";
        }
        String val = raw.trim().toUpperCase(Locale.ROOT);
        if ("AI_PIPELINE".equals(val) || "HYBRID".equals(val)) {
            return val;
        }
        return "APPROVAL";
    }

    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
    }
}
