package com.cudx.cloud.workflow.instance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.workflow.ai.WorkflowActiveBundleSnapshot;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceStartRequest;
import com.cudx.cloud.api.workflow.enums.WorkflowDefinitionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.WorkflowGraphValidator;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowOutboxEventType;
import com.cudx.cloud.workflow.enums.WorkflowOutboxStatus;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 流程实例发起支撑协作者。
 * <p>
 * 负责流程发起元数据解析、发布门禁校验与服务端活跃发布包快照解析、发起阶段版本冻结依赖构建、
 * 审计轨迹登记与 Outbox 降级补偿，以及发起请求的幂等反查与参数摘要校验。
 */
@Slf4j
public final class WorkflowInstanceStartSupport {

    private final WfDefinitionMapper definitionMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WfInstanceMapper instanceMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowFormService workflowFormService;
    private final ObjectMapper objectMapper;
    private final WorkflowReleaseBundleClient releaseBundleClient;
    private final WfOutboxEventMapper outboxMapper;

    /**
     * 构造流程实例发起支撑协作者。
     *
     * @param definitionMapper    流程定义数据访问器
     * @param versionMapper       流程定义版本数据访问器
     * @param instanceMapper      流程实例数据访问器
     * @param workflowEngine      流程执行引擎
     * @param workflowFormService 流程表单校验与权限服务
     * @param objectMapper        JSON 序列化与反序列化器
     * @param releaseBundleClient 试点发布包与 Trace 控制面客户端（可选）
     * @param outboxMapper        Outbox 事件数据访问器（可选）
     */
    public WorkflowInstanceStartSupport(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            ObjectMapper objectMapper,
            WorkflowReleaseBundleClient releaseBundleClient,
            WfOutboxEventMapper outboxMapper
    ) {
        this.definitionMapper = definitionMapper;
        this.versionMapper = versionMapper;
        this.instanceMapper = instanceMapper;
        this.workflowEngine = workflowEngine;
        this.workflowFormService = workflowFormService;
        this.objectMapper = objectMapper;
        this.releaseBundleClient = releaseBundleClient;
        this.outboxMapper = outboxMapper;
    }

    /**
     * 解析后的流程发起生效版本与发布包快照。
     *
     * @param activeBundle 服务端生效发布包快照（非门控且未绑定时为 {@code null}）
     * @param version      最终生效的流程定义版本快照
     * @param graph        最终生效的流程 DAG 图
     */
    public record ResolvedStartVersion(
            WorkflowActiveBundleSnapshot activeBundle,
            WfDefinitionVersionEntity version,
            WorkflowGraph graph
    ) {}

    /**
     * 获取流程发起元数据（含生效版本、表单 Schema 与发起节点字段权限）。
     *
     * @param tenantId     租户 ID
     * @param definitionId 流程定义 ID
     * @return 流程发起元数据视图对象
     */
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
        WfDefinitionVersionEntity defaultVersion = loadVersion(def.getId(), def.getCurrentVersion());
        ResolvedStartVersion resolved = resolveEffectiveStartVersion(tenantId, def, defaultVersion);
        WfDefinitionVersionEntity version = resolved.version();
        WorkflowGraph graph = resolved.graph();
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

    /**
     * 发起新的流程实例，需由调用方在事务边界内调用。
     *
     * @param user 当前登录用户上下文
     * @param req  流程发起请求参数
     * @return 发起并推进后的流程实例实体
     */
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

        WfDefinitionVersionEntity defaultVersion = loadVersion(def.getId(), def.getCurrentVersion());
        ResolvedStartVersion resolved = resolveEffectiveStartVersion(tenantId, def, defaultVersion);
        WorkflowActiveBundleSnapshot activeBundle = resolved.activeBundle();
        WfDefinitionVersionEntity version = resolved.version();
        if (req.expectedVersion() != null && !req.expectedVersion().equals(version.getVersion())) {
            // 当前流程已发布新版本（v{1}），您正在填写的表单基于旧版本（v{0}），请刷新表单确认后再提交
            throw BusinessException.of(
                    WorkflowErrorCode.INSTANCE_START_VERSION_MISMATCH,
                    req.expectedVersion(),
                    version.getVersion()
            );
        }
        WorkflowGraph graph = resolved.graph();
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
        String traceId = resolveCurrentTraceId(instance.getId());
        Map<String, Object> frozenDeps = buildFrozenDependencies(traceId, def, version, activeBundle);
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
     * 结合发布门禁与服务端生效发布包快照，解析流程发起最终应使用的冻结版本与流程 DAG 图。
     *
     * @param tenantId       租户 ID
     * @param def            流程定义实体
     * @param defaultVersion 流程当前发布版本快照
     * @return 解析后的生效发布包、冻结版本与 DAG 图
     */
    private ResolvedStartVersion resolveEffectiveStartVersion(
            String tenantId,
            WfDefinitionEntity def,
            WfDefinitionVersionEntity defaultVersion
    ) {
        // Wave 1 G3/P0-1：识别是否属于必须走发布门禁的试点流程（含受控外部写动作节点或 pilot_ 试点前缀）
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
        return new ResolvedStartVersion(activeBundle, version, graph);
    }

    /**
     * 构建流程实例的冻结依赖快照映射（仅采信服务端生效发布包与当前流程版本，严禁采信请求体指针）。
     *
     * @param traceId      链路追踪 ID
     * @param def          流程定义实体
     * @param version      最终生效的流程定义版本快照
     * @param activeBundle 服务端生效发布包快照（可为 {@code null}）
     * @return 冻结依赖快照映射
     */
    private Map<String, Object> buildFrozenDependencies(
            String traceId,
            WfDefinitionEntity def,
            WfDefinitionVersionEntity version,
            WorkflowActiveBundleSnapshot activeBundle
    ) {
        // P0-1：禁止采信请求体中的版本冻结指针（bundleId/agentAppVersionId/modelSnapshotId 等仅可由服务端生效包写入）
        Map<String, Object> frozenDeps = new LinkedHashMap<>();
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
        return frozenDeps;
    }

    /**
     * 判断流程是否必须受发布门禁管控：包含受控外部写动作审批节点或 {@code flowCode} 以 {@code pilot_} 开头。
     *
     * @param def   流程定义实体
     * @param graph 流程 DAG 图
     * @return 必须受发布门禁管控返回 true，否则返回 false
     */
    boolean requiresReleaseGate(WfDefinitionEntity def, WorkflowGraph graph) {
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
    WorkflowActiveBundleSnapshot resolveServerActiveBundle(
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
    void registerTraceStartWithOutboxFallback(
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
    String resolveCurrentTraceId(UUID instanceId) {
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
    WfInstanceEntity findInstanceByRequestId(String tenantId, String requestId) {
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
    WfInstanceEntity verifyAndReturnExistingStartRequest(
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
    WfInstanceEntity verifyAndReturnIdempotentInstance(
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
    public String computeStartRequestDigest(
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
    String computeLegacyStartRequestDigest(UUID definitionId, String bizKey, Map<String, Object> formMap) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("definitionId", definitionId.toString());
        payload.put("bizKey", bizKey != null ? bizKey : "");
        payload.put("formData", ControlledActionTokenSigner.canonicalizeValue(formMap != null ? formMap : Map.of()));
        return ControlledActionTokenSigner.sha256Hex(writeJsonSafe(payload));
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
     * 规范化租户标识，为空时回退至默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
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
}
