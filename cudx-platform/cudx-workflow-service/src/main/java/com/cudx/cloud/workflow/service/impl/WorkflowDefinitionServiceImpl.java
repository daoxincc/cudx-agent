package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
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
        OffsetDateTime now = OffsetDateTime.now();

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
        validateGraph(req.draftGraph());
        OffsetDateTime now = OffsetDateTime.now();
        String operatorId = resolveOperatorId(user);
        // 严禁全实体 updateById 回写，防止并发保存草稿将发布态 status 与 current_version 覆写回旧值
        LambdaUpdateWrapper<WfDefinitionEntity> updateWrapper = new LambdaUpdateWrapper<WfDefinitionEntity>()
                .eq(WfDefinitionEntity::getId, existing.getId())
                .eq(WfDefinitionEntity::getTenantId, existing.getTenantId())
                .set(WfDefinitionEntity::getDraftGraph, req.draftGraph(), JSONB_TYPE_HANDLER_MAPPING)
                .set(WfDefinitionEntity::getUpdatedBy, operatorId)
                .set(WfDefinitionEntity::getUpdatedAt, now);
        existing.setDraftGraph(req.draftGraph());
        if (req.draftForm() != null && !req.draftForm().isBlank()) {
            existing.setDraftForm(req.draftForm());
            updateWrapper.set(WfDefinitionEntity::getDraftForm, req.draftForm(), JSONB_TYPE_HANDLER_MAPPING);
        }
        existing.setUpdatedBy(operatorId);
        existing.setUpdatedAt(now);
        definitionMapper.update(updateWrapper);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("发布流程新版本")
    public WfDefinitionEntity publish(UserContext user, UUID id) {
        WfDefinitionEntity existing = requireManageableDefinition(user, id);
        validateGraphForPublish(existing.getDraftGraph());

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

        String operatorId = resolveOperatorId(user);
        existing.setCurrentVersion(nextVersion);
        existing.setStatus("PUBLISHED");
        existing.setUpdatedBy(operatorId);
        existing.setUpdatedAt(now);
        definitionMapper.update(
                new LambdaUpdateWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getId, existing.getId())
                        .eq(WfDefinitionEntity::getTenantId, existing.getTenantId())
                        .set(WfDefinitionEntity::getCurrentVersion, nextVersion)
                        .set(WfDefinitionEntity::getStatus, "PUBLISHED")
                        .set(WfDefinitionEntity::getUpdatedBy, operatorId)
                        .set(WfDefinitionEntity::getUpdatedAt, now)
        );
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
        OffsetDateTime now = OffsetDateTime.now();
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

    private WfDefinitionEntity requireManageableDefinition(UserContext user, UUID id) {
        return getByIdInternal(user != null ? user.tenantId() : null, id, user);
    }

    private WorkflowGraph validateGraph(String graphJson) {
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
        return graph;
    }

    /**
     * 发布版本前的严格图结构校验：禁止缺少可达结束节点、出边指向不存在节点、断头节点、未接线的条件分支以及存在不可达入边的并行汇聚节点。
     */
    private void validateGraphForPublish(String graphJson) {
        WorkflowGraph graph = validateGraph(graphJson);
        WorkflowGraph.WorkflowNode startNode = graph.findStartNode();

        Set<String> validNodeIds = new LinkedHashSet<>();
        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node != null && node.id() != null && !node.id().isBlank()) {
                validNodeIds.add(node.id());
            }
        }

        Set<String> reachable = collectReachableNodeIds(graph, startNode.id(), validNodeIds);
        boolean hasReachableEndNode = graph.nodes().stream()
                .anyMatch(n -> n != null
                        && n.id() != null
                        && reachable.contains(n.id())
                        && WorkflowNodeType.END.name().equalsIgnoreCase(n.type()));
        if (!hasReachableEndNode) {
            // 流程画布必须包含至少一个结束节点（END）
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_END_NODE_REQUIRED);
        }

        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node == null || node.id() == null || !reachable.contains(node.id())) {
                continue;
            }
            String nodeDisplay = (node.label() != null && !node.label().isBlank()) ? node.label() : node.id();
            List<WorkflowGraph.WorkflowEdge> outgoing = graph.findOutgoingEdges(node.id(), null);
            if (WorkflowNodeType.END.name().equalsIgnoreCase(node.type())) {
                if (!outgoing.isEmpty()) {
                    // 结束节点【{0}】不允许连接下游节点，请移除其出边
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_END_NODE_OUTGOING_FORBIDDEN,
                            nodeDisplay
                    );
                }
                continue;
            }
            for (WorkflowGraph.WorkflowEdge edge : outgoing) {
                if (edge.target() == null || edge.target().isBlank() || !validNodeIds.contains(edge.target())) {
                    // 流程节点【{0}】的下游连线指向了不存在的目标节点【{1}】
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_EDGE_TARGET_MISSING,
                            nodeDisplay,
                            edge.target() != null ? edge.target() : ""
                    );
                }
            }
            if (WorkflowNodeType.CONDITION.name().equalsIgnoreCase(node.type())) {
                validateConditionNodeBranches(graph, node, nodeDisplay);
            } else if (outgoing.isEmpty()) {
                // 流程节点【{0}】缺少下游连线，请连接至后续节点或结束节点
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_DANGLING_NODE, nodeDisplay);
            }
            if (isAllJoinNode(node)) {
                validateAllJoinReachability(graph, node, reachable, nodeDisplay);
                assertNoMutuallyExclusiveJoinInputs(graph, startNode.id(), node, validNodeIds);
            }
        }
        assertNoCyclesInReachableGraph(graph, startNode.id(), validNodeIds);

        FanInCheckContext fanInCtx = new FanInCheckContext(graph, startNode.id(), validNodeIds, reachable);
        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node == null || node.id() == null || !reachable.contains(node.id())) {
                continue;
            }
            if (WorkflowNodeType.END.name().equalsIgnoreCase(node.type()) || isParallelJoinNode(node)) {
                continue;
            }
            String nodeDisplay = (node.label() != null && !node.label().isBlank()) ? node.label() : node.id();
            assertNoConcurrentFanInWithoutJoin(fanInCtx, node, nodeDisplay);
        }
    }

    private void validateConditionNodeBranches(
            WorkflowGraph graph,
            WorkflowGraph.WorkflowNode node,
            String nodeDisplay
    ) {
        Object rawBranches = node.safeConfig().get("branches");
        if (rawBranches instanceof List<?> branches && !branches.isEmpty()) {
            for (Object item : branches) {
                if (!(item instanceof Map<?, ?> branchMap)) {
                    continue;
                }
                Object rawId = branchMap.get("id");
                String branchId = rawId != null ? String.valueOf(rawId).trim() : "";
                if (branchId.isBlank()) {
                    continue;
                }
                Object rawLabel = branchMap.get("label");
                String branchLabel = (rawLabel != null && !String.valueOf(rawLabel).isBlank())
                        ? String.valueOf(rawLabel).trim()
                        : branchId;
                List<WorkflowGraph.WorkflowEdge> matched = graph.findOutgoingEdges(node.id(), branchId);
                if (matched.isEmpty()) {
                    // 条件分支节点【{0}】的分支【{1}】未连接下游节点
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_UNCONNECTED,
                            nodeDisplay,
                            branchLabel
                    );
                }
            }
            return;
        }
        if (graph.findOutgoingEdges(node.id(), null).isEmpty()) {
            // 流程节点【{0}】缺少下游连线，请连接至后续节点或结束节点
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_DANGLING_NODE, nodeDisplay);
        }
    }

    private void validateAllJoinReachability(
            WorkflowGraph graph,
            WorkflowGraph.WorkflowNode joinNode,
            Set<String> reachable,
            String nodeDisplay
    ) {
        List<WorkflowGraph.WorkflowEdge> incoming = graph.findIncomingEdges(joinNode.id());
        for (WorkflowGraph.WorkflowEdge edge : incoming) {
            if (edge.source() == null || !reachable.contains(edge.source())) {
                // 并行汇聚节点【{0}】存在不可达的上游分支，无法完成汇聚
                throw BusinessException.of(
                        WorkflowErrorCode.DEFINITION_GRAPH_JOIN_INCOMING_UNREACHABLE,
                        nodeDisplay
                );
            }
        }
    }

    /**
     * 校验全量汇聚节点（JOIN ALL）的多个入边源节点之间不存在来自同一条件节点的互斥路径：
     * 若两个不同入边源节点都必须经过某个条件节点 {@code c}，且各自可达分支集合无交集，则单轮执行绝不可能同时到达。
     */
    private void assertNoMutuallyExclusiveJoinInputs(
            WorkflowGraph graph,
            String startNodeId,
            WorkflowGraph.WorkflowNode joinNode,
            Set<String> validNodeIds
    ) {
        Set<String> joinSources = new LinkedHashSet<>();
        for (WorkflowGraph.WorkflowEdge edge : graph.findIncomingEdges(joinNode.id())) {
            if (edge != null && edge.source() != null && !edge.source().isBlank()) {
                joinSources.add(edge.source());
            }
        }
        if (joinSources.size() <= 1) {
            return;
        }
        String joinDisplay = (joinNode.label() != null && !joinNode.label().isBlank())
                ? joinNode.label()
                : joinNode.id();

        for (WorkflowGraph.WorkflowNode condNode : graph.nodes()) {
            if (condNode == null || condNode.id() == null
                    || !WorkflowNodeType.CONDITION.name().equalsIgnoreCase(condNode.type())) {
                continue;
            }
            Set<String> bypassReachable = collectReachableSkippingNode(graph, startNodeId, condNode.id(), validNodeIds);
            Map<String, Set<String>> branchReachability = collectConditionBranchReachability(graph, condNode.id(), validNodeIds);
            if (branchReachability.size() <= 1) {
                continue;
            }

            // 收集必须经过该条件节点的入边源节点及其对应的条件分支集合
            Map<String, Set<String>> sourceToBranches = new LinkedHashMap<>();
            for (String srcId : joinSources) {
                if (bypassReachable.contains(srcId)) {
                    continue;
                }
                Set<String> branches = new LinkedHashSet<>();
                for (Map.Entry<String, Set<String>> entry : branchReachability.entrySet()) {
                    if (entry.getValue().contains(srcId)) {
                        branches.add(entry.getKey());
                    }
                }
                if (!branches.isEmpty()) {
                    sourceToBranches.put(srcId, branches);
                }
            }
            if (sourceToBranches.size() > 1) {
                Set<String> commonBranches = null;
                for (Set<String> branches : sourceToBranches.values()) {
                    if (commonBranches == null) {
                        commonBranches = new LinkedHashSet<>(branches);
                    } else {
                        commonBranches.retainAll(branches);
                    }
                    if (commonBranches.isEmpty()) {
                        break;
                    }
                }
                if (commonBranches == null || commonBranches.isEmpty()) {
                    String condDisplay = (condNode.label() != null && !condNode.label().isBlank())
                            ? condNode.label()
                            : condNode.id();
                    // 并行汇聚节点【{0}】包含来自条件节点【{1}】的互斥入边分支，无法同时到达；请先使用任一汇聚（ANY）合流后再接入全量汇聚（ALL）
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_JOIN_MUTUALLY_EXCLUSIVE_BRANCHES,
                            joinDisplay,
                            condDisplay
                    );
                }
            }
        }
    }

    private record FanInCheckContext(
            WorkflowGraph graph,
            String startNodeId,
            Set<String> validNodeIds,
            Set<String> reachable
    ) {}

    /**
     * 校验非并行汇聚（非 JOIN）、非结束（非 END）节点不存在可并发到达的多条入边：
     * 仅允许来自同一 CONDITION 节点互斥分支的入边合流；若两条入边可并发到达（如来自并行 FORK），
     * 必须先经过显式 PARALLEL(JOIN) 节点声明 ALL/ANY 汇聚策略，防止 HTTP/AI 等节点被重复执行。
     */
    private void assertNoConcurrentFanInWithoutJoin(
            FanInCheckContext ctx,
            WorkflowGraph.WorkflowNode targetNode,
            String targetDisplay
    ) {
        List<WorkflowGraph.WorkflowEdge> reachableIncoming = new ArrayList<>();
        for (WorkflowGraph.WorkflowEdge edge : ctx.graph().findIncomingEdges(targetNode.id())) {
            if (edge != null && edge.source() != null && ctx.reachable().contains(edge.source())) {
                reachableIncoming.add(edge);
            }
        }
        if (reachableIncoming.size() <= 1) {
            return;
        }
        for (int i = 0; i < reachableIncoming.size(); i++) {
            for (int j = i + 1; j < reachableIncoming.size(); j++) {
                if (!areIncomingEdgesMutuallyExclusive(ctx, reachableIncoming.get(i), reachableIncoming.get(j))) {
                    // 流程节点【{0}】存在可并发到达的多条上游入边，请先使用并行汇聚节点（JOIN）合流后再连接
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_CONCURRENT_FAN_IN_REQUIRES_JOIN,
                            targetDisplay
                    );
                }
            }
        }
    }

    private boolean areIncomingEdgesMutuallyExclusive(
            FanInCheckContext ctx,
            WorkflowGraph.WorkflowEdge first,
            WorkflowGraph.WorkflowEdge second
    ) {
        String s1 = first.source();
        String s2 = second.source();
        if (s1.equals(s2)) {
            WorkflowGraph.WorkflowNode srcNode = ctx.graph().findNode(s1);
            if (srcNode != null && WorkflowNodeType.CONDITION.name().equalsIgnoreCase(srcNode.type())) {
                String h1 = first.sourceHandle() != null ? first.sourceHandle().trim() : "";
                String h2 = second.sourceHandle() != null ? second.sourceHandle().trim() : "";
                return !h1.isBlank() && !h2.isBlank() && !h1.equals(h2);
            }
            return false;
        }
        for (WorkflowGraph.WorkflowNode condNode : ctx.graph().nodes()) {
            if (condNode == null || condNode.id() == null
                    || !WorkflowNodeType.CONDITION.name().equalsIgnoreCase(condNode.type())) {
                continue;
            }
            Set<String> bypassReachable = collectReachableSkippingNode(
                    ctx.graph(), ctx.startNodeId(), condNode.id(), ctx.validNodeIds());
            if (bypassReachable.contains(s1) || bypassReachable.contains(s2)) {
                continue;
            }
            Map<String, Set<String>> branchReachability = collectConditionBranchReachability(
                    ctx.graph(), condNode.id(), ctx.validNodeIds());
            Set<String> branches1 = new LinkedHashSet<>();
            Set<String> branches2 = new LinkedHashSet<>();
            for (Map.Entry<String, Set<String>> entry : branchReachability.entrySet()) {
                if (entry.getValue().contains(s1)) {
                    branches1.add(entry.getKey());
                }
                if (entry.getValue().contains(s2)) {
                    branches2.add(entry.getKey());
                }
            }
            if (!branches1.isEmpty() && !branches2.isEmpty()) {
                boolean disjoint = true;
                for (String b : branches1) {
                    if (branches2.contains(b)) {
                        disjoint = false;
                        break;
                    }
                }
                if (disjoint) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isParallelJoinNode(WorkflowGraph.WorkflowNode node) {
        if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
            return false;
        }
        Object rawMode = node.safeConfig().get("mode");
        String mode = rawMode != null ? String.valueOf(rawMode).trim().toUpperCase(Locale.ROOT) : "FORK";
        return "JOIN".equals(mode);
    }

    private Set<String> collectReachableSkippingNode(
            WorkflowGraph graph,
            String startNodeId,
            String skipNodeId,
            Set<String> validNodeIds
    ) {
        Set<String> visited = new LinkedHashSet<>();
        if (startNodeId == null || startNodeId.equals(skipNodeId)) {
            return visited;
        }
        Deque<String> queue = new ArrayDeque<>();
        queue.add(startNodeId);
        visited.add(startNodeId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(current, null)) {
                String target = edge.target();
                if (target != null && !target.equals(skipNodeId)
                        && validNodeIds.contains(target) && visited.add(target)) {
                    queue.add(target);
                }
            }
        }
        return visited;
    }

    private Map<String, Set<String>> collectConditionBranchReachability(
            WorkflowGraph graph,
            String condNodeId,
            Set<String> validNodeIds
    ) {
        Map<String, List<String>> branchStarts = new LinkedHashMap<>();
        int idx = 0;
        for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(condNodeId, null)) {
            if (edge.target() == null || !validNodeIds.contains(edge.target())) {
                continue;
            }
            String key = (edge.sourceHandle() != null && !edge.sourceHandle().isBlank())
                    ? edge.sourceHandle().trim()
                    : "__edge_" + idx;
            idx++;
            branchStarts.computeIfAbsent(key, k -> new ArrayList<>()).add(edge.target());
        }
        Map<String, Set<String>> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : branchStarts.entrySet()) {
            Set<String> reached = new LinkedHashSet<>();
            Deque<String> queue = new ArrayDeque<>();
            for (String target : entry.getValue()) {
                if (reached.add(target)) {
                    queue.add(target);
                }
            }
            while (!queue.isEmpty()) {
                String current = queue.poll();
                for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(current, null)) {
                    String next = edge.target();
                    if (next != null && validNodeIds.contains(next) && reached.add(next)) {
                        queue.add(next);
                    }
                }
            }
            result.put(entry.getKey(), reached);
        }
        return result;
    }

    private Set<String> collectReachableNodeIds(WorkflowGraph graph, String startNodeId, Set<String> validNodeIds) {
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(startNodeId);
        visited.add(startNodeId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(current, null)) {
                if (edge.target() != null && validNodeIds.contains(edge.target()) && visited.add(edge.target())) {
                    queue.add(edge.target());
                }
            }
        }
        return visited;
    }

    /**
     * 基于三色 DFS 检查从 START 可达子图是否存在有向环（含审批回路），确保发布版本严格满足 DAG 约束。
     */
    private void assertNoCyclesInReachableGraph(WorkflowGraph graph, String startNodeId, Set<String> validNodeIds) {
        CycleCheckState state = new CycleCheckState(validNodeIds, new LinkedHashSet<>(), new LinkedHashSet<>());
        dfsCheckCycle(graph, startNodeId, state);
    }

    private record CycleCheckState(Set<String> validNodeIds, Set<String> visiting, Set<String> visited) {}

    private void dfsCheckCycle(WorkflowGraph graph, String nodeId, CycleCheckState state) {
        if (nodeId == null || state.visited().contains(nodeId)) {
            return;
        }
        if (!state.visiting().add(nodeId)) {
            WorkflowGraph.WorkflowNode cycleNode = graph.findNode(nodeId);
            String display = (cycleNode != null && cycleNode.label() != null && !cycleNode.label().isBlank())
                    ? cycleNode.label()
                    : nodeId;
            // 流程画布存在循环连线（节点【{0}】形成回路），请移除回路后再发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_GRAPH_CYCLE_DETECTED, display);
        }
        for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(nodeId, null)) {
            String target = edge.target();
            if (target != null && state.validNodeIds().contains(target)) {
                dfsCheckCycle(graph, target, state);
            }
        }
        state.visiting().remove(nodeId);
        state.visited().add(nodeId);
    }

    private boolean isAllJoinNode(WorkflowGraph.WorkflowNode node) {
        if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
            return false;
        }
        Object rawMode = node.safeConfig().get("mode");
        if (rawMode == null || !"JOIN".equalsIgnoreCase(String.valueOf(rawMode).trim())) {
            return false;
        }
        Object rawStrategy = node.safeConfig().get("joinStrategy");
        return rawStrategy == null || !"ANY".equalsIgnoreCase(String.valueOf(rawStrategy).trim());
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
