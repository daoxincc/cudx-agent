package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.workflow.ai.WorkflowActiveBundleSnapshot;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceStartRequest;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 流程运行实例与人工审批任务服务实现。
 * <p>
 * 负责流程实例的发起、分页监控、详情聚合、终止与失败重试，并将详情字段脱敏、人工任务动作与抄送管理委托给对应协作者。
 */
@Slf4j
@Service
public class WorkflowRuntimeServiceImpl implements WorkflowRuntimeService {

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
                taskActionSupport, ccSupport, null, null);
    }

    /**
     * 完整构造方法，注入受控动作 Mapper 与试点发布包内部客户端（Wave 1 G2/G3）。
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
            @Autowired(required = false) WorkflowReleaseBundleClient releaseBundleClient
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
            throw new BusinessException(404, "流程定义不存在");
        }
        if (!"PUBLISHED".equals(def.getStatus()) || def.getCurrentVersion() == null || def.getCurrentVersion() <= 0) {
            throw new BusinessException(400, "该流程尚未发布或已停用，无法发起");
        }
        // Wave 1 G3：服务端按试点编码（flowCode）自动解析当前唯一生效发布包并锁定整套版本（不信任请求体覆盖）
        WorkflowActiveBundleSnapshot activeBundle = resolveServerActiveBundle(tenantId, def.getFlowCode());
        int targetVersion = (activeBundle != null && activeBundle.workflowVersion() != null && activeBundle.workflowVersion() > 0)
                ? activeBundle.workflowVersion()
                : def.getCurrentVersion();
        WfDefinitionVersionEntity version = loadVersion(def.getId(), targetVersion);
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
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
            throw new BusinessException(400, "流程定义 ID 不能为空");
        }
        String tenantId = normalizeTenant(user.tenantId());
        WfDefinitionEntity def = definitionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getTenantId, tenantId)
                        .eq(WfDefinitionEntity::getId, req.definitionId())
                        .eq(WfDefinitionEntity::getDeleted, false)
        );
        if (def == null) {
            throw new BusinessException(404, "流程定义不存在");
        }
        if (!"PUBLISHED".equals(def.getStatus()) || def.getCurrentVersion() == null || def.getCurrentVersion() <= 0) {
            throw new BusinessException(400, "该流程尚未发布或已停用，无法发起");
        }

        // Wave 1 G3：服务端按试点编码（flowCode）自动解析当前唯一生效发布包并锁定整套版本（不信任请求体覆盖）
        WorkflowActiveBundleSnapshot activeBundle = resolveServerActiveBundle(tenantId, def.getFlowCode());
        int targetVersion = (activeBundle != null && activeBundle.workflowVersion() != null && activeBundle.workflowVersion() > 0)
                ? activeBundle.workflowVersion()
                : def.getCurrentVersion();
        WfDefinitionVersionEntity version = loadVersion(def.getId(), targetVersion);
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        Map<String, Object> formMap = workflowFormService.filterAndValidateForStart(
                version.getFormSchema(), graph, req.formData());
        String normalizedBizKey = req.bizKey() != null ? req.bizKey().trim() : "";
        String normalizedRequestId = req.requestId() != null && !req.requestId().isBlank()
                ? req.requestId().trim()
                : null;
        String requestDigest = normalizedRequestId != null
                ? computeStartRequestDigest(def.getId(), normalizedBizKey, formMap)
                : null;
        if (normalizedRequestId != null) {
            WfInstanceEntity existing = findInstanceByRequestId(tenantId, normalizedRequestId);
            if (existing != null) {
                return verifyAndReturnIdempotentInstance(existing, requestDigest);
            }
        }
        Map<String, Object> rootVariables = new LinkedHashMap<>();
        rootVariables.put("start", formMap);

        String starterName = (user.username() != null && !user.username().isBlank()) ? user.username() : user.userId();
        String title = (req.title() != null && !req.title().isBlank())
                ? req.title().trim()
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
        Map<String, Object> frozenDeps = new LinkedHashMap<>();
        if (req.frozenDependencies() != null && !req.frozenDependencies().isEmpty()) {
            frozenDeps.putAll(req.frozenDependencies());
        }
        String traceId = resolveCurrentTraceId(instance.getId());
        frozenDeps.put("traceId", traceId);
        if (activeBundle != null) {
            // 服务端生效包强制覆盖关键版本指针，确保激活或回退后新发起流程自动切换到唯一生效组合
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
                    return verifyAndReturnIdempotentInstance(concurrentExisting, requestDigest);
                }
                throw new BusinessException(409, "并发幂等发起冲突，请重试查询流程实例");
            }
        } else {
            instanceMapper.insert(instance);
        }

        if (activeBundle != null) {
            registerTraceStartSafe(tenantId, traceId, instance.getId().toString(), activeBundle);
        }

        workflowEngine.start(instance, graph);
        return instanceMapper.selectById(instance.getId());
    }

    private WorkflowActiveBundleSnapshot resolveServerActiveBundle(String tenantId, String pilotCode) {
        if (releaseBundleClient == null || pilotCode == null || pilotCode.isBlank()) {
            return null;
        }
        try {
            R<WorkflowActiveBundleSnapshot> resp = releaseBundleClient.getActiveBundle(tenantId, pilotCode.trim());
            if (resp != null && resp.code() == 0 && resp.data() != null && resp.data().bundleId() != null) {
                return resp.data();
            }
        } catch (Exception ex) {
            log.warn("Failed to resolve active release bundle for pilot {}: {}", pilotCode, ex.getMessage());
        }
        return null;
    }

    private void registerTraceStartSafe(
            String tenantId,
            String traceId,
            String runId,
            WorkflowActiveBundleSnapshot activeBundle
    ) {
        if (releaseBundleClient == null || activeBundle == null) {
            return;
        }
        try {
            releaseBundleClient.registerTraceStart(new WorkflowTraceStartRequest(
                    tenantId,
                    traceId,
                    runId,
                    activeBundle.bundleId(),
                    activeBundle.agentAppVersionId(),
                    activeBundle.modelSnapshotId()
            ));
        } catch (Exception ex) {
            log.warn("Failed to register trace start for instance {} bundle {}: {}",
                    runId, activeBundle.bundleId(), ex.getMessage());
        }
    }

    private String resolveCurrentTraceId(UUID instanceId) {
        AuditRequestContext ctx = AuditRequestContextHolder.get();
        if (ctx != null && ctx.traceId() != null && !ctx.traceId().isBlank()) {
            return ctx.traceId().trim();
        }
        return "wf-" + instanceId;
    }

    private WfInstanceEntity findInstanceByRequestId(String tenantId, String requestId) {
        return instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, tenantId)
                        .eq(WfInstanceEntity::getRequestId, requestId)
        );
    }

    private WfInstanceEntity verifyAndReturnIdempotentInstance(WfInstanceEntity existing, String expectedDigest) {
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getStarterId());
        if (existing.getRequestDigest() == null || !existing.getRequestDigest().equalsIgnoreCase(expectedDigest)) {
            throw new BusinessException(409, "同一幂等请求标识（requestId）已用于不同参数的流程申请，拒绝复用");
        }
        return existing;
    }

    private String computeStartRequestDigest(UUID definitionId, String bizKey, Map<String, Object> formMap) {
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
            throw new BusinessException(404, "流程实例不存在");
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
            throw new BusinessException(404, "流程实例不存在");
        }
        boolean isStarter = user.userId() != null && user.userId().equals(instance.getStarterId());
        if (!isStarter && !isAdmin(user)) {
            throw new BusinessException(403, "仅发起人或管理员可终止该流程实例");
        }
        if (!WorkflowInstanceStatus.RUNNING.name().equals(instance.getStatus())
                && !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())
                && !WorkflowInstanceStatus.WAITING_ACTION.name().equals(instance.getStatus())) {
            throw new BusinessException(400, "当前流程实例已结束，无需终止");
        }

        OffsetDateTime now = OffsetDateTime.now();
        // Wave 1 G2/P1：混合等待时终止流程必须保护/取消关联受控外部动作，防止恢复任务认领已批准动作继续写入
        if (controlledActionMapper != null) {
            Long inFlightOrConfirmed = controlledActionMapper.selectCount(
                    new LambdaQueryWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getInstanceId, instanceId)
                            .in(WfControlledActionEntity::getStatus, List.of(
                                    ControlledActionStatus.EXECUTING.name(),
                                    ControlledActionStatus.ACCEPTED.name(),
                                    ControlledActionStatus.CONFIRMED.name(),
                                    ControlledActionStatus.RECONCILED_CONFIRMED.name(),
                                    ControlledActionStatus.RESULT_UNKNOWN.name()
                            )));
            if (inFlightOrConfirmed != null && inFlightOrConfirmed > 0) {
                throw new BusinessException(409, "当前流程存在执行中或已确认生效的外部受控动作，禁止直接终止，请先完成核对或人工对账");
            }
            controlledActionMapper.update(
                    new LambdaUpdateWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getInstanceId, instanceId)
                            .in(WfControlledActionEntity::getStatus, List.of(
                                    ControlledActionStatus.PENDING_APPROVAL.name(),
                                    ControlledActionStatus.APPROVED.name()
                            ))
                            .set(WfControlledActionEntity::getStatus, ControlledActionStatus.CANCELLED.name())
                            .set(WfControlledActionEntity::getExternalMessage,
                                    "流程实例已终止，取消尚未执行的受控外部动作"
                                            + (reason != null && !reason.isBlank() ? "：" + reason.trim() : ""))
                            .set(WfControlledActionEntity::getUpdatedAt, now)
            );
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
                        .in(WfNodeExecutionEntity::getStatus, List.of("RUNNING", "WAITING", "WAITING_JOIN", "WAITING_ACTION"))
                        .set(WfNodeExecutionEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                        .set(WfNodeExecutionEntity::getFinishedAt, now)
        );

        instance.setStatus(WorkflowInstanceStatus.CANCELLED.name());
        instance.setCurrentNodeIds("[]");
        instance.setErrorMessage(reason != null && !reason.isBlank() ? reason.trim() : "已由 " + user.username() + " 终止");
        instance.setFinishedAt(now);
        instance.setUpdatedAt(now);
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
            throw new BusinessException(404, "流程实例不存在");
        }
        boolean isStarter = user != null && user.userId() != null && user.userId().equals(instance.getStarterId());
        if (!isStarter && !isAdmin(user)) {
            DataScopeValidator.assertCanAccess(user, instance.getOrgId(), instance.getStarterId());
        }
        if (!WorkflowInstanceStatus.FAILED.name().equals(instance.getStatus())) {
            throw new BusinessException(400, "仅执行失败（FAILED）状态的流程实例支持重试");
        }
        List<WfNodeExecutionEntity> failedExecs = nodeExecutionMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getStatus, "FAILED")
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        ).getRecords();
        WfNodeExecutionEntity failedExec = failedExecs.isEmpty() ? null : failedExecs.get(0);
        if (failedExec == null) {
            throw new BusinessException(400, "未找到可重试的失败节点记录");
        }

        WfDefinitionVersionEntity version = loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        workflowEngine.jumpToNode(instance, graph, failedExec.getNodeId());
        return instanceMapper.selectById(instanceId);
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

    private WfDefinitionVersionEntity loadVersion(UUID definitionId, Integer version) {
        WfDefinitionVersionEntity entity = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, definitionId)
                        .eq(WfDefinitionVersionEntity::getVersion, version)
        );
        if (entity == null) {
            throw new BusinessException(404, "流程发布版本快照不存在");
        }
        return entity;
    }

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

    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("Failed to parse workflow JSON map: {}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    private boolean isAdmin(UserContext user) {
        return user != null && (user.admin()
                || (user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase)));
    }

    /**
     * 校验当前用户是否有权查看指定流程实例详情（放行发起人、管理员、任务经办人、抄送人及数据权限覆盖范围内的成员）。
     */
    private void assertCanViewInstance(UserContext user, WfInstanceEntity instance, List<WfTaskEntity> tasks) {
        if (user == null || !user.isAuthenticated()) {
            throw BusinessException.unauthorized("未登录或身份凭证无效");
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
        throw BusinessException.forbidden("无权查看该流程实例详情");
    }

    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
    }
}
