package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.workflow.ai.WorkflowActiveBundleSnapshot;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceStartRequest;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowDefinitionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowOutboxEventType;
import com.cudx.cloud.workflow.enums.WorkflowOutboxStatus;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.WorkflowGraphValidator;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 流程运行实例与人工审批任务服务实现。
 * <p>
 * 负责流程实例的发起、分页监控、详情聚合、终止与失败重试，并将详情字段脱敏、人工任务动作与抄送管理委托给对应协作者。
 */
@Slf4j
@Service
public class WorkflowRuntimeServiceImpl implements WorkflowRuntimeService {

    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=" + PgJsonbStringTypeHandler.class.getName();

    private final WfDefinitionMapper definitionMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfTaskMapper taskMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowFormService workflowFormService;
    private final ObjectMapper objectMapper;
    private final WorkflowDetailViewSupport detailViewSupport;
    private final WorkflowTaskActionSupport taskActionSupport;
    private final WorkflowCcSupport ccSupport;
    private final WfControlledActionMapper controlledActionMapper;
    private final WorkflowReleaseBundleClient releaseBundleClient;
    private final WfOutboxEventMapper outboxMapper;

    /**
     * 兼容 11 参构造方法（用于既有单元测试）。
     */
    public WorkflowRuntimeServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            ObjectMapper objectMapper,
            WorkflowDetailViewSupport detailViewSupport,
            WorkflowTaskActionSupport taskActionSupport,
            WorkflowCcSupport ccSupport
    ) {
        this(definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, workflowFormService, objectMapper, detailViewSupport,
                taskActionSupport, ccSupport, null, null, null);
    }

    /**
     * 兼容 13 参构造方法（用于既有集成测试）。
     */
    public WorkflowRuntimeServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            ObjectMapper objectMapper,
            WorkflowDetailViewSupport detailViewSupport,
            WorkflowTaskActionSupport taskActionSupport,
            WorkflowCcSupport ccSupport,
            WfControlledActionMapper controlledActionMapper,
            WorkflowReleaseBundleClient releaseBundleClient
    ) {
        this(definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, workflowFormService, objectMapper, detailViewSupport,
                taskActionSupport, ccSupport, controlledActionMapper, releaseBundleClient, null);
    }

    /**
     * 完整构造方法，注入受控动作 Mapper、试点发布包内部客户端与 Outbox 持久化重试 Mapper（Wave 1 G2/G3）。
     */
    @Autowired
    public WorkflowRuntimeServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            ObjectMapper objectMapper,
            WorkflowDetailViewSupport detailViewSupport,
            WorkflowTaskActionSupport taskActionSupport,
            WorkflowCcSupport ccSupport,
            @Autowired(required = false) WfControlledActionMapper controlledActionMapper,
            @Autowired(required = false) WorkflowReleaseBundleClient releaseBundleClient,
            @Autowired(required = false) WfOutboxEventMapper outboxMapper
    ) {
        this.definitionMapper = definitionMapper;
        this.versionMapper = versionMapper;
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.taskMapper = taskMapper;
        this.workflowEngine = workflowEngine;
        this.workflowFormService = workflowFormService;
        this.objectMapper = objectMapper;
        this.detailViewSupport = detailViewSupport;
        this.taskActionSupport = taskActionSupport;
        this.ccSupport = ccSupport;
        this.controlledActionMapper = controlledActionMapper;
        this.releaseBundleClient = releaseBundleClient;
        this.outboxMapper = outboxMapper;
    }

    @Override
    public WorkflowStartMetaVO getStartMeta(String tenantId, UUID definitionId) {
        WfDefinitionEntity def = definitionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getTenantId, normalizeTenant(tenantId))
                        .eq(WfDefinitionEntity::getId, definitionId)
                        .eq(WfDefinitionEntity::getDeleted, false)
        );
        if (def == null) {
            // 流程定义不存在
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_NOT_FOUND);
        }
        if (!WorkflowDefinitionStatus.PUBLISHED.name().equals(def.getStatus())
                || def.getCurrentVersion() == null || def.getCurrentVersion() <= 0) {
            // 该流程尚未发布或已停用，无法发起
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_UNAVAILABLE_FOR_START);
        }
        // Wave 1 G3/P0-1：识别是否属于必须走发布门禁的试点流程（含受控外部写动作节点或 pilot_ 试点前缀）
        WfDefinitionVersionEntity defaultVersion = loadVersion(def.getId(), def.getCurrentVersion());
        WorkflowGraph defaultGraph = workflowEngine.parseGraph(defaultVersion.getGraphJson());
        boolean releaseGatedPilot = requiresReleaseGate(def, defaultGraph);
        WorkflowActiveBundleSnapshot activeBundle = resolveServerActiveBundle(
                tenantId, def.getFlowCode(), releaseGatedPilot);
        WfDefinitionVersionEntity version;
        if (activeBundle != null) {
            // P0-1：强校验发布包绑定的 workflowDefinitionId 与当前流程完全一致且 workflowVersion 非空，严禁跨流程套用或静默回退当前版本
            if (activeBundle.workflowDefinitionId() == null
                    || !def.getId().equals(activeBundle.workflowDefinitionId())) {
                // 生效发布包绑定的流程定义（{0}）与当前发起流程（{1}）不一致，拒绝绕过评测门禁发起
                throw BusinessException.of(WorkflowErrorCode.BUNDLE_DEFINITION_MISMATCH,
                        activeBundle.workflowDefinitionId(), def.getId());
            }
            if (activeBundle.workflowVersion() == null || activeBundle.workflowVersion() <= 0) {
                // 生效发布包缺少冻结的流程版本号，拒绝回退使用当前版本发起
                throw BusinessException.of(WorkflowErrorCode.BUNDLE_MISSING_WORKFLOW_VERSION);
            }
            if (activeBundle.agentAppId() == null || activeBundle.agentAppVersionId() == null) {
                // 生效发布包缺少冻结的 agentAppId 或 agentAppVersionId，拒绝读取最新可变 Agent 版本发起
                throw BusinessException.of(WorkflowErrorCode.BUNDLE_MISSING_FROZEN_AGENT);
            }
            if (activeBundle.modelSnapshotId() == null) {
                // 生效发布包缺少冻结的模型配置快照 modelSnapshotId，拒绝发起
                throw BusinessException.of(WorkflowErrorCode.BUNDLE_MISSING_MODEL_SNAPSHOT);
            }
            version = activeBundle.workflowVersion().equals(defaultVersion.getVersion())
                    ? defaultVersion
                    : loadVersion(def.getId(), activeBundle.workflowVersion());
        } else {
            version = defaultVersion;
        }
        WorkflowGraph graph = version == defaultVersion
                ? defaultGraph
                : workflowEngine.parseGraph(version.getGraphJson());
        Map<String, String> startPerms = workflowFormService.resolveStartPermissionNames(version.getFormSchema(), graph);
        return new WorkflowStartMetaVO(
                def.getId(),
                def.getFlowCode(),
                def.getFlowName(),
                version.getVersion(),
                version.getFormSchema(),
                startPerms
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("发起工作流实例")
    public WfInstanceEntity startInstance(UserContext user, StartInstanceRequest req) {
        if (req == null || req.definitionId() == null) {
            // 流程定义 ID 不能为空
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_ID_REQUIRED);
        }
        String tenantId = normalizeTenant(user.tenantId());
        String normalizedBizKey = req.bizKey() != null ? req.bizKey().trim() : "";
        String normalizedRequestId = req.requestId() != null && !req.requestId().isBlank()
                ? req.requestId().trim()
                : null;

        // 幂等查询前置：若同一 requestId 的实例已成功落库，即使期间流程被停用、发布门禁变更或新版表单调整，
        // 也应使用原实例冻结的版本快照校验摘要并直接返回原实例，避免响应丢失重试时误报“无法发起”
        if (normalizedRequestId != null) {
            WfInstanceEntity existing = findInstanceByRequestId(tenantId, normalizedRequestId);
            if (existing != null) {
                return verifyAndReturnExistingStartRequest(existing, req, normalizedBizKey);
            }
        }

        WfDefinitionEntity def = definitionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getTenantId, tenantId)
                        .eq(WfDefinitionEntity::getId, req.definitionId())
                        .eq(WfDefinitionEntity::getDeleted, false)
        );
        if (def == null) {
            // 流程定义不存在
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_NOT_FOUND);
        }
        if (!WorkflowDefinitionStatus.PUBLISHED.name().equals(def.getStatus())
                || def.getCurrentVersion() == null || def.getCurrentVersion() <= 0) {
            // 该流程尚未发布或已停用，无法发起
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_UNAVAILABLE_FOR_START);
        }

        // Wave 1 G3/P0-1：识别是否属于必须走发布门禁的试点流程（含受控外部写动作节点或 pilot_ 试点前缀）
        WfDefinitionVersionEntity defaultVersion = loadVersion(def.getId(), def.getCurrentVersion());
        WorkflowGraph defaultGraph = workflowEngine.parseGraph(defaultVersion.getGraphJson());
        boolean releaseGatedPilot = requiresReleaseGate(def, defaultGraph);
        WorkflowActiveBundleSnapshot activeBundle = resolveServerActiveBundle(
                tenantId, def.getFlowCode(), releaseGatedPilot);
        WfDefinitionVersionEntity version;
        if (activeBundle != null) {
            // P0-1：强校验发布包绑定的 workflowDefinitionId 与当前流程完全一致且 workflowVersion 非空，严禁跨流程套用或静默回退当前版本
            if (activeBundle.workflowDefinitionId() == null
                    || !def.getId().equals(activeBundle.workflowDefinitionId())) {
                // 生效发布包绑定的流程定义（{0}）与当前发起流程（{1}）不一致，拒绝绕过评测门禁发起
                throw BusinessException.of(WorkflowErrorCode.BUNDLE_DEFINITION_MISMATCH,
                        activeBundle.workflowDefinitionId(), def.getId());
            }
            if (activeBundle.workflowVersion() == null || activeBundle.workflowVersion() <= 0) {
                // 生效发布包缺少冻结的流程版本号，拒绝回退使用当前版本发起
                throw BusinessException.of(WorkflowErrorCode.BUNDLE_MISSING_WORKFLOW_VERSION);
            }
            if (activeBundle.agentAppId() == null || activeBundle.agentAppVersionId() == null) {
                // 生效发布包缺少冻结的 agentAppId 或 agentAppVersionId，拒绝读取最新可变 Agent 版本发起
                throw BusinessException.of(WorkflowErrorCode.BUNDLE_MISSING_FROZEN_AGENT);
            }
            if (activeBundle.modelSnapshotId() == null) {
                // 生效发布包缺少冻结的模型配置快照 modelSnapshotId，拒绝发起
                throw BusinessException.of(WorkflowErrorCode.BUNDLE_MISSING_MODEL_SNAPSHOT);
            }
            version = activeBundle.workflowVersion().equals(defaultVersion.getVersion())
                    ? defaultVersion
                    : loadVersion(def.getId(), activeBundle.workflowVersion());
        } else {
            version = defaultVersion;
        }
        WorkflowGraph graph = version == defaultVersion
                ? defaultGraph
                : workflowEngine.parseGraph(version.getGraphJson());
        // 复用与发布一致的图结构校验，阻断升级前已发布的缺陷版本继续发起新实例（不影响在途实例与幂等查询）
        WorkflowGraphValidator.validateForPublish(graph);
        Map<String, Object> formMap = workflowFormService.filterAndValidateForStart(
                version.getFormSchema(), graph, req.formData());
        String normalizedExplicitTitle = req.title() != null ? req.title().trim() : "";
        String requestDigest = normalizedRequestId != null
                ? computeStartRequestDigest(def.getId(), normalizedBizKey, normalizedExplicitTitle, formMap)
                : null;
        Map<String, Object> rootVariables = new LinkedHashMap<>();
        rootVariables.put("start", formMap);

        String starterName = (user.username() != null && !user.username().isBlank()) ? user.username() : user.userId();
        String title = !normalizedExplicitTitle.isBlank()
                ? normalizedExplicitTitle
                : starterName + " 发起的「" + def.getFlowName() + "」";

        OffsetDateTime now = OffsetDateTime.now();
        WfInstanceEntity instance = new WfInstanceEntity();
        instance.setId(UuidV7Util.nextId());
        instance.setTenantId(tenantId);
        instance.setOrgId(user.activeOrgUuid());
        instance.setDefinitionId(def.getId());
        instance.setVersion(version.getVersion());
        instance.setFlowCode(def.getFlowCode());
        instance.setFlowName(def.getFlowName());
        instance.setTitle(title);
        instance.setBizKey(normalizedBizKey);
        instance.setRequestId(normalizedRequestId);
        instance.setRequestDigest(requestDigest);
        instance.setStarterId(user.userId());
        instance.setStarterName(starterName);
        instance.setStatus(WorkflowInstanceStatus.RUNNING.name());
        instance.setCurrentNodeIds("[]");
        instance.setFormData(writeJsonSafe(formMap));
        instance.setVariables(writeJsonSafe(rootVariables));
        // P0-1：禁止采信请求体中的版本冻结指针（bundleId/agentAppVersionId/modelSnapshotId 等仅可由服务端生效包写入）
        Map<String, Object> frozenDeps = new LinkedHashMap<>();
        String traceId = resolveCurrentTraceId(instance.getId());
        frozenDeps.put("traceId", traceId);
        if (activeBundle != null) {
            frozenDeps.put("bundleId", activeBundle.bundleId().toString());
            frozenDeps.put("releaseBundleId", activeBundle.bundleId().toString());
            frozenDeps.put("pilotCode", activeBundle.pilotCode());
            if (activeBundle.agentAppId() != null) {
                frozenDeps.put("agentAppId", activeBundle.agentAppId().toString());
            }
            if (activeBundle.agentAppVersionId() != null) {
                frozenDeps.put("agentAppVersionId", activeBundle.agentAppVersionId().toString());
            }
            if (activeBundle.modelDefinitionId() != null) {
                frozenDeps.put("modelDefinitionId", activeBundle.modelDefinitionId().toString());
            }
            if (activeBundle.modelSnapshotId() != null) {
                frozenDeps.put("modelSnapshotId", activeBundle.modelSnapshotId().toString());
            }
            if (activeBundle.bundleFingerprint() != null && !activeBundle.bundleFingerprint().isBlank()) {
                frozenDeps.put("bundleFingerprint", activeBundle.bundleFingerprint());
            }
        }
        frozenDeps.put("workflowDefinitionId", def.getId().toString());
        frozenDeps.put("workflowVersion", version.getVersion());
        instance.setFrozenDependencies(writeJsonSafe(frozenDeps));
        instance.setStartedAt(now);
        instance.setUpdatedAt(now);
        if (normalizedRequestId != null) {
            // 使用 PostgreSQL 原生 ON CONFLICT DO NOTHING 避免并发唯一键冲突导致事务进入 25P02 aborted 状态
            int inserted = instanceMapper.insertIgnoreRequestIdConflict(instance);
            if (inserted == 0) {
                WfInstanceEntity concurrentExisting = findInstanceByRequestId(tenantId, normalizedRequestId);
                if (concurrentExisting != null) {
                    String legacyDigest = computeLegacyStartRequestDigest(def.getId(), normalizedBizKey, formMap);
                    return verifyAndReturnIdempotentInstance(
                            concurrentExisting, requestDigest, legacyDigest, normalizedExplicitTitle);
                }
                // 并发幂等发起冲突，请重试查询流程实例
                throw BusinessException.of(WorkflowErrorCode.INSTANCE_CONCURRENT_IDEMPOTENT_CONFLICT);
            }
        } else {
            instanceMapper.insert(instance);
        }

        if (activeBundle != null) {
            registerTraceStartWithOutboxFallback(tenantId, traceId, instance.getId(), activeBundle);
        }

        workflowEngine.start(instance, graph);
        return instanceMapper.selectById(instance.getId());
    }

    /**
     * 判断流程是否必须受发布门禁管控：包含受控外部写动作审批节点或 {@code flowCode} 以 {@code pilot_} 开头。
     *
     * @param def   流程定义实体
     * @param graph 流程 DAG 图
     * @return 必须受发布门禁管控返回 true，否则返回 false
     */
    private boolean requiresReleaseGate(WfDefinitionEntity def, WorkflowGraph graph) {
        if (graph != null && graph.nodes() != null) {
            for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
                Map<String, Object> cfg = node.safeConfig();
                Object rawCode = cfg.get("controlledActionCode");
                if (rawCode != null && !String.valueOf(rawCode).isBlank()) {
                    return true;
                }
            }
        }
        return def.getFlowCode() != null && def.getFlowCode().trim().toLowerCase(Locale.ROOT).startsWith("pilot_");
    }

    /**
     * 向控制面查询当前试点生效发布包；对受发布门禁管控的试点流程强制 fail-closed，拒绝无包或异常降级。
     *
     * @param tenantId          租户 ID
     * @param pilotCode         试点或流程编码
     * @param releaseGatedPilot 是否属于受发布门禁管控的试点流程
     * @return 生效发布包快照（非门控流程未绑定发布包时返回 {@code null}）
     */
    private WorkflowActiveBundleSnapshot resolveServerActiveBundle(
            String tenantId,
            String pilotCode,
            boolean releaseGatedPilot
    ) {
        if (pilotCode == null || pilotCode.isBlank()) {
            if (releaseGatedPilot) {
                // 受控试点流程缺少试点编码，禁止绕过发布门禁发起
                throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_PILOT_CODE_REQUIRED);
            }
            return null;
        }
        if (releaseBundleClient == null) {
            if (releaseGatedPilot) {
                // 发布门禁服务未就绪，受控试点流程按 fail-closed 拒绝发起
                throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_SERVICE_NOT_READY);
            }
            return null;
        }
        try {
            R<WorkflowActiveBundleSnapshot> resp = releaseBundleClient.getActiveBundle(tenantId, pilotCode.trim());
            if (resp != null && resp.code() == 409) {
                if (resp.message() != null && !resp.message().isBlank()) {
                    // 透传控制面 409 冲突提示：{0}
                    throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_BUNDLE_CONFLICT, resp.message());
                }
                // 当前试点生效发布包不完整或存在冲突，禁止发起流程
                throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_BUNDLE_CONFLICT_DEFAULT);
            }
            if (resp == null || resp.code() != 0) {
                if (releaseGatedPilot) {
                    // 发布门禁查询返回异常，受控试点流程拒绝降级发起
                    throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_RESPONSE_ABNORMAL);
                }
                return null;
            }
            if (resp.data() == null || resp.data().bundleId() == null) {
                if (releaseGatedPilot) {
                    // 当前试点【{0}】尚未激活通过评测的生效发布包，禁止发起
                    throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_NO_ACTIVE_BUNDLE, pilotCode.trim());
                }
                return null;
            }
            return resp.data();
        } catch (BusinessException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 409) {
                String msg = extractRemoteErrorMessage(ex.getResponseBodyAsString(), null);
                log.warn("发布门禁明确拒绝流程 {} 的生效发布包（HTTP 409），原因：{}", pilotCode, msg);
                if (msg != null && !msg.isBlank()) {
                    // 透传控制面 HTTP 409 冲突提示：{0}
                    throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_BUNDLE_CONFLICT, msg);
                }
                // 当前试点生效发布包不完整或存在冲突，禁止发起流程
                throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_BUNDLE_CONFLICT_DEFAULT);
            }
            if (releaseGatedPilot) {
                log.error("发布门禁返回 HTTP {}（门控试点 {}），原因：{}",
                        ex.getStatusCode().value(), pilotCode, ex.getMessage());
                // 发布门禁服务查询失败，受控试点流程按 fail-closed 拒绝发起
                throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_LOOKUP_FAILED);
            }
            log.warn("非门控流程 {} 查询生效发布包失败（HTTP {}），原因：{}",
                    pilotCode, ex.getStatusCode().value(), ex.getMessage());
            return null;
        } catch (Exception ex) {
            if (releaseGatedPilot) {
                log.error("门控试点 {} 查询发布门禁失败，原因：{}", pilotCode, ex.getMessage());
                // 发布门禁服务查询失败，受控试点流程按 fail-closed 拒绝发起
                throw BusinessException.of(WorkflowErrorCode.RELEASE_GATE_LOOKUP_FAILED);
            }
            log.warn("非门控流程 {} 查询生效发布包失败，原因：{}", pilotCode, ex.getMessage());
            return null;
        }
    }

    /**
     * 从远程 HTTP 错误响应体中解析 {@code message} 字段，解析失败时返回兜底文案。
     *
     * @param responseBody    远程响应体 JSON
     * @param fallbackMessage 兜底提示文案
     * @return 解析到的错误消息或兜底文案
     */
    private String extractRemoteErrorMessage(String responseBody, String fallbackMessage) {
        if (responseBody == null || responseBody.isBlank()) {
            return fallbackMessage;
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            String msg = root.path("message").asText("");
            if (!msg.isBlank()) {
                return msg;
            }
        } catch (Exception ex) {
            log.debug("解析远程错误响应体失败，原因：{}", ex.getMessage());
        }
        return fallbackMessage;
    }

    /**
     * 向控制面登记流程实例的 Trace 启动快照，远程失败时落库 Outbox 异步补偿重试。
     *
     * @param tenantId     租户 ID
     * @param traceId      链路追踪 ID
     * @param instanceId   流程实例 ID
     * @param activeBundle 生效发布包快照
     */
    private void registerTraceStartWithOutboxFallback(
            String tenantId,
            String traceId,
            UUID instanceId,
            WorkflowActiveBundleSnapshot activeBundle
    ) {
        if (releaseBundleClient == null || activeBundle == null) {
            return;
        }
        WorkflowTraceStartRequest traceReq = new WorkflowTraceStartRequest(
                tenantId,
                traceId,
                instanceId.toString(),
                activeBundle.bundleId(),
                activeBundle.agentAppVersionId(),
                activeBundle.modelSnapshotId()
        );
        try {
            R<Void> resp = releaseBundleClient.registerTraceStart(traceReq);
            if (resp != null && resp.code() == 0) {
                return;
            }
            enqueueTraceStartOutbox(tenantId, instanceId, traceReq,
                    resp != null && resp.message() != null ? resp.message() : "远程 Trace 登记返回非 0 响应");
        } catch (Exception ex) {
            log.warn("登记流程实例 {}（bundleId={}）Trace 启动快照失败，已转入 Outbox 异步重试，原因：{}",
                    instanceId, activeBundle.bundleId(), ex.getMessage());
            enqueueTraceStartOutbox(tenantId, instanceId, traceReq, ex.getMessage());
        }
    }

    /**
     * 将 Trace 启动登记请求写入持久化 Outbox 表以支持异步补偿重试。
     *
     * @param tenantId   租户 ID
     * @param instanceId 流程实例 ID
     * @param traceReq   Trace 启动登记请求
     * @param errorMsg   首次调用失败原因
     */
    private void enqueueTraceStartOutbox(
            String tenantId,
            UUID instanceId,
            WorkflowTraceStartRequest traceReq,
            String errorMsg
    ) {
        if (outboxMapper == null) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        WfOutboxEventEntity outbox = new WfOutboxEventEntity();
        outbox.setId(UuidV7Util.nextId());
        outbox.setTenantId(tenantId);
        outbox.setActionId(instanceId);
        outbox.setInstanceId(instanceId);
        outbox.setEventType(WorkflowOutboxEventType.TRACE_START_SYNC.name());
        outbox.setDedupKey("trace:start:" + instanceId);
        outbox.setPayloadJson(writeJsonSafe(traceReq));
        outbox.setStatus(WorkflowOutboxStatus.PENDING.name());
        outbox.setRetryCount(0);
        outbox.setNextRetryAt(now.plusSeconds(10));
        outbox.setLastError(errorMsg);
        outbox.setCreatedAt(now);
        outbox.setUpdatedAt(now);
        outboxMapper.insertIgnoreConflict(outbox);
    }

    /**
     * 获取当前请求上下文的 Trace ID，缺失时按流程实例 ID 生成稳定回退值。
     *
     * @param instanceId 流程实例 ID
     * @return 链路追踪 ID
     */
    private String resolveCurrentTraceId(UUID instanceId) {
        AuditRequestContext ctx = AuditRequestContextHolder.get();
        if (ctx != null && ctx.traceId() != null && !ctx.traceId().isBlank()) {
            return ctx.traceId().trim();
        }
        return "wf-" + instanceId;
    }

    /**
     * 按租户与幂等请求标识（requestId）查询已落库的流程实例。
     *
     * @param tenantId  租户 ID
     * @param requestId 幂等请求标识
     * @return 已存在的流程实例（不存在返回 {@code null}）
     */
    private WfInstanceEntity findInstanceByRequestId(String tenantId, String requestId) {
        return instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, tenantId)
                        .eq(WfInstanceEntity::getRequestId, requestId)
        );
    }

    /**
     * 幂等重试命中已落库实例时，基于该实例冻结的版本快照校验参数摘要与访问权限，不依赖当前定义启停状态或新版表单。
     *
     * @param existing         已存在的同 requestId 流程实例
     * @param req              当前发起流程请求
     * @param normalizedBizKey 规范化后的业务主键
     * @return 校验通过的原流程实例
     */
    private WfInstanceEntity verifyAndReturnExistingStartRequest(
            WfInstanceEntity existing,
            StartInstanceRequest req,
            String normalizedBizKey
    ) {
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getStarterId());
        if (existing.getDefinitionId() == null || !existing.getDefinitionId().equals(req.definitionId())) {
            // 同一幂等请求标识（requestId）已用于不同参数的流程申请，拒绝复用
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_IDEMPOTENT_DIGEST_MISMATCH);
        }
        Map<String, Object> formMap;
        WfDefinitionVersionEntity frozenVersion = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, existing.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, existing.getVersion())
        );
        if (frozenVersion != null) {
            WorkflowGraph frozenGraph = workflowEngine.parseGraph(frozenVersion.getGraphJson());
            formMap = workflowFormService.filterAndValidateForStart(
                    frozenVersion.getFormSchema(), frozenGraph, req.formData());
        } else {
            formMap = req.formData() != null ? new LinkedHashMap<>(req.formData()) : Map.of();
        }
        String normalizedExplicitTitle = req.title() != null ? req.title().trim() : "";
        String expectedDigest = computeStartRequestDigest(
                existing.getDefinitionId(), normalizedBizKey, normalizedExplicitTitle, formMap);
        String legacyDigest = computeLegacyStartRequestDigest(
                existing.getDefinitionId(), normalizedBizKey, formMap);
        return verifyAndReturnIdempotentInstance(existing, expectedDigest, legacyDigest, normalizedExplicitTitle);
    }

    /**
     * 校验已落库实例的数据权限与请求摘要是否与当前幂等重试请求一致（兼容不含 title 的旧版摘要）。
     *
     * @param existing                已存在的流程实例
     * @param expectedDigest          当前请求的新版摘要
     * @param legacyDigest            当前请求的旧版兼容摘要
     * @param normalizedExplicitTitle 规范化后的显式标题
     * @return 校验通过的原流程实例
     */
    private WfInstanceEntity verifyAndReturnIdempotentInstance(
            WfInstanceEntity existing,
            String expectedDigest,
            String legacyDigest,
            String normalizedExplicitTitle
    ) {
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getStarterId());
        String storedDigest = existing.getRequestDigest();
        if (storedDigest == null) {
            // 同一幂等请求标识（requestId）已用于不同参数的流程申请，拒绝复用
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_IDEMPOTENT_DIGEST_MISMATCH);
        }
        if (storedDigest.equalsIgnoreCase(expectedDigest)) {
            return existing;
        }
        // 兼容升级前不含 title 字段的存量摘要：命中旧摘要且标题一致时放行，修改标题仍返回 409
        if (legacyDigest != null
                && storedDigest.equalsIgnoreCase(legacyDigest)
                && isLegacyTitleConsistent(existing, normalizedExplicitTitle)) {
            return existing;
        }
        // 同一幂等请求标识（requestId）已用于不同参数的流程申请，拒绝复用
        throw BusinessException.of(WorkflowErrorCode.INSTANCE_IDEMPOTENT_DIGEST_MISMATCH);
    }

    /**
     * 校验旧版摘要模式下重试请求的标题与已存实例标题（含默认生成标题）是否一致。
     *
     * @param existing                已存在的流程实例
     * @param normalizedExplicitTitle 规范化后的显式标题
     * @return 标题一致返回 {@code true}
     */
    private boolean isLegacyTitleConsistent(WfInstanceEntity existing, String normalizedExplicitTitle) {
        String existingTitle = existing.getTitle() != null ? existing.getTitle().trim() : "";
        if (normalizedExplicitTitle != null && !normalizedExplicitTitle.isBlank()) {
            return normalizedExplicitTitle.equals(existingTitle);
        }
        if (existingTitle.isBlank()) {
            return true;
        }
        String starterName = existing.getStarterName() != null ? existing.getStarterName() : "";
        String flowName = existing.getFlowName() != null ? existing.getFlowName() : "";
        String defaultTitle = starterName + " 发起的「" + flowName + "」";
        return defaultTitle.equals(existingTitle);
    }

    /**
     * 计算流程发起请求的规范化 SHA-256 摘要（包含 definitionId、bizKey、title 与规范化表单数据）。
     *
     * @param definitionId 流程定义 ID
     * @param bizKey       业务主键
     * @param title        显式标题
     * @param formMap      校验过滤后的表单数据
     * @return SHA-256 十六进制摘要
     */
    private String computeStartRequestDigest(
            UUID definitionId,
            String bizKey,
            String title,
            Map<String, Object> formMap
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("definitionId", definitionId.toString());
        payload.put("bizKey", bizKey != null ? bizKey : "");
        payload.put("title", title != null ? title : "");
        payload.put("formData", ControlledActionTokenSigner.canonicalizeValue(formMap != null ? formMap : Map.of()));
        return ControlledActionTokenSigner.sha256Hex(writeJsonSafe(payload));
    }

    /**
     * 计算不含 title 字段的旧版兼容发起请求摘要，用于平滑兼容存量幂等记录。
     *
     * @param definitionId 流程定义 ID
     * @param bizKey       业务主键
     * @param formMap      校验过滤后的表单数据
     * @return 旧版 SHA-256 十六进制摘要
     */
    private String computeLegacyStartRequestDigest(UUID definitionId, String bizKey, Map<String, Object> formMap) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("definitionId", definitionId.toString());
        payload.put("bizKey", bizKey != null ? bizKey : "");
        payload.put("formData", ControlledActionTokenSigner.canonicalizeValue(formMap != null ? formMap : Map.of()));
        return ControlledActionTokenSigner.sha256Hex(writeJsonSafe(payload));
    }

    @Override
    public PageResult<WfInstanceEntity> pageInstances(String tenantId, WorkflowPageQuery query) {
        LambdaQueryWrapper<WfInstanceEntity> wrapper = new LambdaQueryWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getTenantId, normalizeTenant(tenantId))
                .orderByDesc(WfInstanceEntity::getStartedAt);
        UserContext currentUser = UserContextHolder.get();
        if (currentUser != null && currentUser.isAuthenticated()) {
            DataScopeHelper.apply(wrapper, currentUser, WfInstanceEntity::getOrgId, WfInstanceEntity::getStarterId);
        }
        applyInstanceFilter(wrapper, query);
        Page<WfInstanceEntity> page = instanceMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    public PageResult<WfInstanceEntity> pageMyStarted(UserContext user, WorkflowPageQuery query) {
        LambdaQueryWrapper<WfInstanceEntity> wrapper = new LambdaQueryWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                .eq(WfInstanceEntity::getStarterId, user.userId())
                .orderByDesc(WfInstanceEntity::getStartedAt);
        applyInstanceFilter(wrapper, query);
        Page<WfInstanceEntity> page = instanceMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    public WorkflowInstanceDetailVO getInstanceDetail(UserContext user, UUID instanceId, UUID taskId) {
        WfInstanceEntity instance = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfInstanceEntity::getId, instanceId)
        );
        if (instance == null) {
            // 流程实例不存在
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NOT_FOUND);
        }
        WfDefinitionVersionEntity version = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion())
        );
        List<WfNodeExecutionEntity> executions = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .orderByAsc(WfNodeExecutionEntity::getStartedAt)
        );
        List<WfTaskEntity> tasks = taskMapper.selectList(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instanceId)
                        .orderByAsc(WfTaskEntity::getCreatedAt)
                        .orderByAsc(WfTaskEntity::getSequenceOrder)
        );
        assertCanViewInstance(user, instance, tasks);
        String graphJson = version != null ? version.getGraphJson() : "{\"nodes\":[],\"edges\":[]}";
        String formSchema = version != null ? version.getFormSchema() : "[]";
        WorkflowGraph graph = workflowEngine.parseGraph(graphJson);

        Map<String, String> fieldPermissions = detailViewSupport.resolveDetailFieldPermissions(
                user, instance, taskId,
                new WorkflowDetailViewSupport.DetailPermissionContext(formSchema, graph, executions, tasks));

        Map<String, Object> rawFormData = readJsonMap(instance.getFormData());
        Map<String, Object> maskedFormData = workflowFormService.maskHiddenFields(rawFormData, fieldPermissions);
        instance.setFormData(writeJsonSafe(maskedFormData));
        detailViewSupport.maskHiddenExecutionFormChanges(executions, fieldPermissions);
        List<WfNodeExecutionEntity> mergedExecutions = detailViewSupport.consolidateJoinExecutions(executions, graph);
        detailViewSupport.enrichTaskAssigneeNames(instance.getTenantId(), tasks);

        return new WorkflowInstanceDetailVO(
                instance,
                graphJson,
                formSchema,
                fieldPermissions,
                mergedExecutions,
                tasks
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("终止工作流实例")
    public void terminateInstance(UserContext user, UUID instanceId, String reason) {
        instanceMapper.lockInstanceExclusive(instanceId);
        WfInstanceEntity instance = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfInstanceEntity::getId, instanceId)
        );
        if (instance == null) {
            // 流程实例不存在
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NOT_FOUND);
        }
        boolean isStarter = user.userId() != null && user.userId().equals(instance.getStarterId());
        if (!isStarter && !isAdmin(user)) {
            // 仅发起人或管理员可终止该流程实例
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_TERMINATE_FORBIDDEN);
        }
        if (!WorkflowInstanceStatus.RUNNING.name().equals(instance.getStatus())
                && !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())
                && !WorkflowInstanceStatus.WAITING_ACTION.name().equals(instance.getStatus())) {
            // 当前流程实例已结束，无需终止
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_ALREADY_ENDED);
        }

        OffsetDateTime now = OffsetDateTime.now();
        // Wave 1 G2/P0-3：固定加锁顺序 wf_instance -> wf_controlled_action（FOR UPDATE），彻底消除与后台认领的并发竞态
        if (controlledActionMapper != null) {
            List<WfControlledActionEntity> lockedActions =
                    controlledActionMapper.lockAllByInstanceIdForUpdate(instanceId);
            for (WfControlledActionEntity act : lockedActions) {
                String st = act.getStatus();
                if (ControlledActionStatus.EXECUTING.name().equals(st)
                        || ControlledActionStatus.ACCEPTED.name().equals(st)
                        || ControlledActionStatus.CONFIRMED.name().equals(st)
                        || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st)
                        || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)) {
                    // 当前流程存在执行中或已确认生效的外部受控动作，禁止直接终止，请先完成核对或人工对账
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_ACTIVE_CONTROLLED_ACTION_BLOCKS_TERMINATE);
                }
            }
            for (WfControlledActionEntity act : lockedActions) {
                String st = act.getStatus();
                if (ControlledActionStatus.PENDING_APPROVAL.name().equals(st)
                        || ControlledActionStatus.APPROVED.name().equals(st)) {
                    controlledActionMapper.update(
                            new LambdaUpdateWrapper<WfControlledActionEntity>()
                                    .eq(WfControlledActionEntity::getId, act.getId())
                                    .set(WfControlledActionEntity::getStatus, ControlledActionStatus.CANCELLED.name())
                                    .set(WfControlledActionEntity::getExternalMessage,
                                            "流程实例已终止，取消尚未执行的受控外部动作"
                                                    + (reason != null && !reason.isBlank() ? "：" + reason.trim() : ""))
                                    .set(WfControlledActionEntity::getUpdatedAt, now)
                    );
                }
            }
        }

        taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instanceId)
                        .in(WfTaskEntity::getStatus, List.of(
                                WorkflowTaskStatus.PENDING.name(),
                                WorkflowTaskStatus.WAITING_TURN.name()))
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                        .set(WfTaskEntity::getHandledAt, now)
        );
        nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.RUNNING.name(),
                                WorkflowNodeExecutionStatus.WAITING.name(),
                                WorkflowNodeExecutionStatus.WAITING_JOIN.name(),
                                WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
                        .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.CANCELLED.name())
                        .set(WfNodeExecutionEntity::getFinishedAt, now)
        );

        instance.setStatus(WorkflowInstanceStatus.CANCELLED.name());
        instance.setCurrentNodeIds("[]");
        instance.setErrorMessage(reason != null && !reason.isBlank() ? reason.trim() : "已由 " + user.username() + " 终止");
        instance.setFinishedAt(now);
        instanceMapper.updateById(instance);
    }

    @Override
    public PageResult<WfTaskEntity> pageMyTasks(UserContext user, String mode, WorkflowPageQuery query) {
        return taskActionSupport.pageMyTasks(user, mode, query);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("办理工作流审批任务")
    public WfInstanceEntity handleTask(UserContext user, UUID taskId, HandleTaskRequest req) {
        return taskActionSupport.handleTask(user, taskId, req);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("转办工作流审批任务")
    public void transferTask(UserContext user, UUID taskId, TransferTaskRequest req) {
        taskActionSupport.transferTask(user, taskId, req);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("加签工作流审批任务")
    public void addSignTask(UserContext user, UUID taskId, AddSignTaskRequest req) {
        taskActionSupport.addSignTask(user, taskId, req);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("驳回并退回工作流审批任务")
    public WfInstanceEntity returnTask(UserContext user, UUID taskId, ReturnTaskRequest req) {
        return taskActionSupport.returnTask(user, taskId, req);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("重试失败工作流实例")
    public WfInstanceEntity retryFailedInstance(UserContext user, UUID instanceId) {
        instanceMapper.lockInstanceExclusive(instanceId);
        WfInstanceEntity instance = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfInstanceEntity::getId, instanceId)
        );
        if (instance == null) {
            // 流程实例不存在
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NOT_FOUND);
        }
        boolean isStarter = user != null && user.userId() != null && user.userId().equals(instance.getStarterId());
        if (!isStarter && !isAdmin(user)) {
            DataScopeValidator.assertCanAccess(user, instance.getOrgId(), instance.getStarterId());
        }
        if (!WorkflowInstanceStatus.FAILED.name().equals(instance.getStatus())) {
            // 仅执行失败（FAILED）状态的流程实例支持重试
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_RETRY_ONLY_FAILED);
        }
        List<WfNodeExecutionEntity> failedExecs = nodeExecutionMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.FAILED.name())
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        ).getRecords();
        WfNodeExecutionEntity failedExec = failedExecs.isEmpty() ? null : failedExecs.get(0);
        if (failedExec == null) {
            // 未找到可重试的失败节点记录
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NO_RETRYABLE_NODE);
        }

        WfDefinitionVersionEntity version = loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        List<WfControlledActionEntity> lockedActions =
                assertControlledActionsSafeForRetry(instanceId, failedExec.getId());
        List<String> retryNodeIds = buildIncrementalRetryNodeIds(
                new RetryRecoveryInput(instance, graph, failedExec, lockedActions));
        if (retryNodeIds.size() == 1) {
            workflowEngine.jumpToNode(instance, graph, retryNodeIds.get(0));
        } else {
            workflowEngine.jumpToNodes(instance, graph, retryNodeIds);
        }
        return instanceMapper.selectById(instanceId);
    }

    private record RetryRecoveryInput(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            WfNodeExecutionEntity failedExec,
            List<WfControlledActionEntity> lockedActions
    ) {}

    /**
     * 失败重试前按全局锁序检查同实例受控外部动作状态：
     * <ul>
     *   <li>若存在在途或结果未明动作（EXECUTING/ACCEPTED/RESULT_UNKNOWN），一律禁止重试；</li>
     *   <li>若待重试的失败节点本身已绑定确认生效的外部动作，或同实例存在已确认生效但本地回写尚未完成（非 DONE）的外部动作，
     *       一律禁止直接重试，须先完成或补做本地回写；</li>
     *   <li>对于其他分支已 CONFIRMED + WRITEBACK_DONE 的受控动作，不再阻断重试，由精准增量恢复保留其已生效结果。</li>
     * </ul>
     *
     * @param instanceId            流程实例 ID
     * @param failedNodeExecutionId 待重试的失败节点执行记录 ID
     * @return 已加行锁的同实例受控动作列表
     */
    private List<WfControlledActionEntity> assertControlledActionsSafeForRetry(
            UUID instanceId,
            UUID failedNodeExecutionId
    ) {
        if (controlledActionMapper == null || instanceId == null) {
            return List.of();
        }
        List<WfControlledActionEntity> lockedActions =
                controlledActionMapper.lockAllByInstanceIdForUpdate(instanceId);
        if (lockedActions == null || lockedActions.isEmpty()) {
            return List.of();
        }
        for (WfControlledActionEntity act : lockedActions) {
            String st = act != null ? act.getStatus() : null;
            if (ControlledActionStatus.EXECUTING.name().equals(st)
                    || ControlledActionStatus.ACCEPTED.name().equals(st)
                    || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)) {
                // 当前流程存在执行中或结果待核对的外部受控动作，禁止重试，请先完成核对或人工对账
                throw BusinessException.of(WorkflowErrorCode.INSTANCE_RETRY_BLOCKED_BY_INFLIGHT_ACTION);
            }
            if (ControlledActionStatus.CONFIRMED.name().equals(st)
                    || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st)) {
                boolean isFailedNodeAction = failedNodeExecutionId != null
                        && failedNodeExecutionId.equals(act.getNodeExecutionId());
                boolean writebackDone = ControlledActionWritebackStatus.DONE.name().equals(
                        act.getWritebackStatus());
                if (isFailedNodeAction || !writebackDone) {
                    // 当前并行分支存在已确认生效的外部受控动作，禁止回退分叉节点重跑以防重复写入
                    throw BusinessException.of(WorkflowErrorCode.INSTANCE_RETRY_BLOCKED_BY_CONFIRMED_ACTION);
                }
            }
        }
        return lockedActions;
    }

    /**
     * 构建精准增量重试起点列表：
     * <ol>
     *   <li>以失败节点本身为核心重试起点（不回退重跑已完成的分支，也不重跑已生效的受控动作）；</li>
     *   <li>扫描同实例在本次失败收敛窗口内被连带取消（CANCELLED）的所有非 JOIN 兄弟节点（同时覆盖嵌套并行的内层与外层）：
     *       <ul>
     *         <li>若该兄弟节点已绑定 CONFIRMED + WRITEBACK_DONE 受控动作：将其执行记录恢复为 COMPLETED、
     *             同步回填完成输出（含 actionId / externalReceiptId / writebackStatus）至节点输出与实例变量，
     *             并将其下游加入推进队列；</li>
     *         <li>否则将该兄弟节点本身加入本轮重试起点，一并恢复派单。</li>
     *       </ul>
     *   </li>
     *   <li>合并失败瞬间仍停留在引擎队列中、尚未出队建档的兄弟节点（来自失败节点 {@code output_data.pendingQueueNodeIds}），
     *       确保未启动的并行分支不被遗漏。</li>
     * </ol>
     *
     * @param input 增量重试恢复上下文输入
     * @return 待重新推进的节点 ID 列表
     */
    private List<String> buildIncrementalRetryNodeIds(RetryRecoveryInput input) {
        WfInstanceEntity instance = input.instance();
        UUID instanceId = instance != null ? instance.getId() : null;
        WorkflowGraph graph = input.graph();
        WfNodeExecutionEntity failedExec = input.failedExec();

        Set<String> retryNodeIds = new LinkedHashSet<>();
        if (failedExec.getNodeId() != null && !failedExec.getNodeId().isBlank()) {
            retryNodeIds.add(failedExec.getNodeId());
        }

        // 收集已 CONFIRMED + WRITEBACK_DONE 的动作，按 nodeExecutionId 索引
        Map<UUID, WfControlledActionEntity> doneActionByExecId = new LinkedHashMap<>();
        for (WfControlledActionEntity act : input.lockedActions()) {
            if (act == null || act.getNodeExecutionId() == null) {
                continue;
            }
            boolean confirmed = ControlledActionStatus.CONFIRMED.name().equals(act.getStatus())
                    || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(act.getStatus());
            if (confirmed && ControlledActionWritebackStatus.DONE.name().equals(act.getWritebackStatus())) {
                doneActionByExecId.put(act.getNodeExecutionId(), act);
            }
        }

        Set<String> restoredCompletedNodeIds = new LinkedHashSet<>();
        OffsetDateTime failedAt = failedExec.getFinishedAt();
        if (failedAt != null && instanceId != null) {
            List<WfNodeExecutionEntity> allExecs = nodeExecutionMapper.selectList(
                    new LambdaQueryWrapper<WfNodeExecutionEntity>()
                            .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                            .orderByDesc(WfNodeExecutionEntity::getStartedAt)
                            .orderByDesc(WfNodeExecutionEntity::getId)
            );
            if (allExecs != null && !allExecs.isEmpty()) {
                // 先按 nodeId 取每个节点的最新一条执行记录，彻底屏蔽已被后续 COMPLETED 覆盖的历史 CANCELLED 记录
                Map<String, WfNodeExecutionEntity> latestByNode = new LinkedHashMap<>();
                for (WfNodeExecutionEntity exec : allExecs) {
                    if (exec == null || exec.getNodeId() == null) {
                        continue;
                    }
                    latestByNode.putIfAbsent(exec.getNodeId(), exec);
                }
                // 仅保留最新状态仍为 CANCELLED 且落于本次失败收敛窗口 [failedAt, failedAt + 5s] 内的非 JOIN 兄弟节点
                Map<String, WfNodeExecutionEntity> latestCancelledByNode = new LinkedHashMap<>();
                for (WfNodeExecutionEntity latest : latestByNode.values()) {
                    if (latest.getNodeId().equals(failedExec.getNodeId())) {
                        continue;
                    }
                    if (!WorkflowNodeExecutionStatus.CANCELLED.name().equals(latest.getStatus())) {
                        continue;
                    }
                    OffsetDateTime cancelledAt = latest.getFinishedAt();
                    if (cancelledAt == null
                            || cancelledAt.isBefore(failedAt)
                            || cancelledAt.isAfter(failedAt.plusSeconds(5))) {
                        continue;
                    }
                    WorkflowGraph.WorkflowNode node = graph != null ? graph.findNode(latest.getNodeId()) : null;
                    if (isParallelJoinNode(node)) {
                        continue;
                    }
                    latestCancelledByNode.put(latest.getNodeId(), latest);
                }

                OffsetDateTime now = OffsetDateTime.now();
                Map<String, Object> instanceVariables = null;
                boolean variablesUpdated = false;
                for (WfNodeExecutionEntity cancelled : latestCancelledByNode.values()) {
                    WfControlledActionEntity doneAction = doneActionByExecId.get(cancelled.getId());
                    if (doneAction != null) {
                        // 该分支受控动作已生效且本地回写 DONE：严禁重跑审批或二次外部写入，
                        // 直接恢复节点为 COMPLETED、回填与正常续跑一致的完成输出（含 externalReceiptId）并续推下游
                        Map<String, Object> actionOutput = new LinkedHashMap<>();
                        actionOutput.put("actionId", doneAction.getId().toString());
                        actionOutput.put("externalReceiptId",
                                doneAction.getExternalReceiptId() != null ? doneAction.getExternalReceiptId() : "");
                        actionOutput.put("writebackStatus", ControlledActionWritebackStatus.DONE.name());
                        String actionOutputJson = writeJsonSafe(actionOutput);
                        int restored = nodeExecutionMapper.update(
                                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                                        .eq(WfNodeExecutionEntity::getId, cancelled.getId())
                                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.CANCELLED.name())
                                        .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.COMPLETED.name())
                                        .set(WfNodeExecutionEntity::getOutputData, actionOutputJson,
                                                JSONB_TYPE_HANDLER_MAPPING)
                                        .set(WfNodeExecutionEntity::getFinishedAt, now)
                        );
                        restoredCompletedNodeIds.add(cancelled.getNodeId());
                        if (instanceVariables == null) {
                            instanceVariables = readVariablesMap(instance.getVariables());
                        }
                        instanceVariables.put(cancelled.getNodeId(), actionOutput);
                        if (restored > 0 && graph != null) {
                            WorkflowGraph.WorkflowNode completedNode = graph.findNode(cancelled.getNodeId());
                            workflowEngine.dispatchNodeCompleteListener(
                                    instance, completedNode, cancelled.getId(), instanceVariables);
                        }
                        variablesUpdated = true;
                        if (graph != null) {
                            for (WorkflowGraph.WorkflowEdge edge : graph.findOutgoingEdges(cancelled.getNodeId(), null)) {
                                if (edge.target() != null && !edge.target().isBlank()) {
                                    retryNodeIds.add(edge.target());
                                }
                            }
                        }
                    } else {
                        // 无已生效外部动作的内/外层被取消兄弟分支：加入本轮重试起点一并恢复派单
                        retryNodeIds.add(cancelled.getNodeId());
                    }
                }
                if (variablesUpdated) {
                    instance.setVariables(writeJsonSafe(instanceVariables));
                }
            }
        }

        // 合并失败瞬间仍停留在引擎队列中、尚未出队的节点（含未启动兄弟分支与已入队的 JOIN 节点）
        for (String queuedNodeId : extractPendingQueueNodeIds(failedExec.getOutputData())) {
            if (queuedNodeId == null || queuedNodeId.isBlank()
                    || restoredCompletedNodeIds.contains(queuedNodeId)) {
                continue;
            }
            retryNodeIds.add(queuedNodeId);
        }
        return new java.util.ArrayList<>(retryNodeIds);
    }

    /**
     * 从失败节点输出 JSON 中提取失败瞬间仍停留在引擎队列中尚未出队的节点 ID 列表。
     *
     * @param outputDataJson 失败节点输出 JSON
     * @return 待补跑队列节点 ID 列表
     */
    private List<String> extractPendingQueueNodeIds(String outputDataJson) {
        if (outputDataJson == null || outputDataJson.isBlank()) {
            return List.of();
        }
        try {
            Map<String, Object> outputMap = objectMapper.readValue(
                    outputDataJson, new TypeReference<Map<String, Object>>() {});
            Object raw = outputMap != null ? outputMap.get(WorkflowEngine.OUTPUT_KEY_PENDING_QUEUE_NODES) : null;
            if (!(raw instanceof List<?> list) || list.isEmpty()) {
                return List.of();
            }
            List<String> result = new java.util.ArrayList<>(list.size());
            for (Object item : list) {
                if (item != null) {
                    String s = String.valueOf(item).trim();
                    if (!s.isBlank()) {
                        result.add(s);
                    }
                }
            }
            return result;
        } catch (Exception ex) {
            log.debug("从失败节点输出解析 pendingQueueNodeIds 失败，原因：{}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * 将流程实例变量 JSON 安全反序列化为可变有序映射，解析失败时返回空映射。
     *
     * @param variablesJson 实例变量 JSON 字符串
     * @return 变量映射
     */
    private Map<String, Object> readVariablesMap(String variablesJson) {
        if (variablesJson == null || variablesJson.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(
                    variablesJson, new TypeReference<Map<String, Object>>() {});
            return parsed != null ? new LinkedHashMap<>(parsed) : new LinkedHashMap<>();
        } catch (Exception ex) {
            log.debug("解析流程实例变量 JSON 失败，原因：{}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 判断流程节点是否为并行汇聚（PARALLEL JOIN）网关。
     *
     * @param node 流程定义节点
     * @return 为并行汇聚节点返回 {@code true}
     */
    private boolean isParallelJoinNode(WorkflowGraph.WorkflowNode node) {
        if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
            return false;
        }
        return ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.JOIN;
    }

    @Override
    public PageResult<WfCcRecordEntity> pageMyCc(UserContext user, WorkflowPageQuery query) {
        return ccSupport.pageMyCc(user, query);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markCcRead(UserContext user, UUID ccId) {
        ccSupport.markCcRead(user, ccId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markAllCcRead(UserContext user) {
        ccSupport.markAllCcRead(user);
    }

    /**
     * 按流程定义 ID 与版本号加载发布版本快照，不存在时抛出业务异常。
     *
     * @param definitionId 流程定义 ID
     * @param version      版本号
     * @return 流程定义版本快照实体
     */
    private WfDefinitionVersionEntity loadVersion(UUID definitionId, Integer version) {
        WfDefinitionVersionEntity entity = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, definitionId)
                        .eq(WfDefinitionVersionEntity::getVersion, version)
        );
        if (entity == null) {
            // 流程发布版本快照不存在
            throw BusinessException.of(WorkflowErrorCode.VERSION_SNAPSHOT_NOT_FOUND);
        }
        return entity;
    }

    /**
     * 为流程实例分页查询条件附加关键字模糊匹配与状态过滤条件。
     *
     * @param wrapper MyBatis-Plus 查询包装器
     * @param query   分页查询参数
     */
    private void applyInstanceFilter(LambdaQueryWrapper<WfInstanceEntity> wrapper, WorkflowPageQuery query) {
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(WfInstanceEntity::getTitle, kw)
                    .or()
                    .like(WfInstanceEntity::getFlowName, kw)
                    .or()
                    .like(WfInstanceEntity::getStarterName, kw));
        }
        if (query.status() != null && !query.status().isBlank()) {
            wrapper.eq(WfInstanceEntity::getStatus, query.status().trim().toUpperCase(Locale.ROOT));
        }
    }

    /**
     * 将 JSON 字符串安全解析为有序键值映射，解析失败时记录告警并返回空映射。
     *
     * @param json JSON 字符串
     * @return 有序键值映射
     */
    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("解析工作流 JSON 映射失败，原因：{}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 将对象安全序列化为 JSON 字符串。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    /**
     * 判断当前用户是否具备管理员身份或系统内置管理员角色。
     *
     * @param user 当前登录用户上下文
     * @return 为管理员返回 {@code true}
     */
    private boolean isAdmin(UserContext user) {
        return user != null && (user.admin()
                || (user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase)));
    }

    /**
     * 校验当前用户是否有权查看指定流程实例详情（放行发起人、管理员、任务经办人、抄送人及数据权限覆盖范围内的成员）。
     *
     * @param user     当前登录用户上下文
     * @param instance 流程实例实体
     * @param tasks    流程实例下的审批任务列表
     */
    private void assertCanViewInstance(UserContext user, WfInstanceEntity instance, List<WfTaskEntity> tasks) {
        if (user == null || !user.isAuthenticated()) {
            // 未登录或身份凭证无效
            throw BusinessException.of(WorkflowErrorCode.CREDENTIALS_INVALID);
        }
        if (isAdmin(user) || user.canAccessAllOrgs()) {
            return;
        }
        if (user.userId() != null && user.userId().equals(instance.getStarterId())) {
            return;
        }
        boolean isTaskParticipant = tasks != null && tasks.stream()
                .anyMatch(t -> user.userId() != null && user.userId().equals(t.getAssigneeId()));
        if (isTaskParticipant) {
            return;
        }
        if (DataScopeValidator.canAccess(user, instance.getOrgId(), instance.getStarterId())) {
            return;
        }
        if (ccSupport != null && ccSupport.hasCcRecord(user.tenantId(), instance.getId(), user.userId())) {
            return;
        }
        // 无权查看该流程实例详情
        throw BusinessException.of(WorkflowErrorCode.INSTANCE_VIEW_FORBIDDEN);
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
}
