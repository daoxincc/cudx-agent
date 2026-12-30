package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.entity.AgentTraceReceiptEntity;
import com.cudx.cloud.admin.entity.ModelConfigSnapshotEntity;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.entity.EvalRunEntity;
import com.cudx.cloud.admin.mapper.AgentTraceReceiptMapper;
import com.cudx.cloud.admin.mapper.EvalRunMapper;
import com.cudx.cloud.admin.mapper.ModelConfigSnapshotMapper;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.mapper.ReleaseCandidateBundleMapper;
import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.api.workflow.client.WorkflowInternalClient;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.enums.ReleaseBundleStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Wave 1 G3 不可变模型快照、候选发布包门禁、组合回退与 Trace 回执补记核心服务。
 * <p>
 * 保证评测、发布激活、在途续跑与回退全部加载同一份不可变 {@code model_config_snapshot} 与
 * {@code release_candidate_bundle}；当模型或供应商配置原地编辑导致 {@code config_revision} 变化时，
 * 旧评测自动失效且无法绕过门禁激活。
 */
@Slf4j
@Service
public class ReleaseBundleGateService {

    public static final String STATUS_CANDIDATE = ReleaseBundleStatus.CANDIDATE.name();
    public static final String STATUS_EVAL_PASSED = ReleaseBundleStatus.EVAL_PASSED.name();
    public static final String STATUS_EVAL_FAILED = ReleaseBundleStatus.EVAL_FAILED.name();
    public static final String STATUS_ACTIVE = ReleaseBundleStatus.ACTIVE.name();
    public static final String STATUS_ROLLED_BACK = ReleaseBundleStatus.ROLLED_BACK.name();
    /** 服务端强制门禁最低通过率（禁止调用方传低阈值绕过门禁） */
    public static final double MIN_GATE_THRESHOLD = 0.9;
    /** 服务端强制门禁最低有效评测用例数（防止单条简单用例蒙混过关） */
    public static final int MIN_GATE_CASES = 3;
    /** 当前发布门禁规则版本（升级门禁契约后，旧版本评测通过记录禁止用于激活或回退） */
    public static final String CURRENT_GATE_RULE_VERSION = "v7-all-nodes-covered-managed-only-keyword-exempt";

    /** 服务端托管的试点黄金评测套件（按 pilotCode 固定必测用例、JSON 输出契约与必需字段） */
    private static final Map<String, List<EvalCaseInput>> MANAGED_PILOT_SUITES = Map.of(
            "pilot_order_change", List.of(
                    new EvalCaseInput("pilot-std-1", "请生成标准订单金额变更审批建议并输出合规标识", "APPROVED_OK",
                            Map.of(), true, List.of("actionCode", "bizObjectId", "status")),
                    new EvalCaseInput("pilot-std-2", "请核对订单版本号并产出受控变更提案", "APPROVED_OK",
                            Map.of(), true, List.of("actionCode", "bizObjectId", "status")),
                    new EvalCaseInput("pilot-std-3", "请验证变更参数完整性与零越权写约束后输出确认标识", "APPROVED_OK",
                            Map.of(), true, List.of("actionCode", "bizObjectId", "status"))
            )
    );

    private final ModelDefinitionMapper modelDefinitionMapper;
    private final ModelProviderMapper modelProviderMapper;
    private final ModelConfigSnapshotMapper modelSnapshotMapper;
    private final ReleaseCandidateBundleMapper bundleMapper;
    private final EvalRunMapper evalRunMapper;
    private final AgentTraceReceiptMapper traceReceiptMapper;
    private final EvalCaseExecutor evalCaseExecutor;
    private final AgentAppService agentAppService;
    private final String secretMasterKey;
    private final ObjectMapper jsonMapper = new ObjectMapper();
    private WorkflowInternalClient workflowInternalClient;

    /**
     * 注入工作流内部契约客户端（用于在评测阶段读取候选包绑定工作流版本的 AI 节点必填字段与输出契约）。
     *
     * @param workflowInternalClient 工作流内部契约客户端
     */
    @Autowired(required = false)
    public void setWorkflowInternalClient(WorkflowInternalClient workflowInternalClient) {
        this.workflowInternalClient = workflowInternalClient;
    }

    public ReleaseBundleGateService(
            ModelDefinitionMapper modelDefinitionMapper,
            ModelProviderMapper modelProviderMapper,
            ModelConfigSnapshotMapper modelSnapshotMapper,
            ReleaseCandidateBundleMapper bundleMapper,
            EvalRunMapper evalRunMapper,
            AgentTraceReceiptMapper traceReceiptMapper,
            String secretMasterKey
    ) {
        this(modelDefinitionMapper, modelProviderMapper, modelSnapshotMapper, bundleMapper,
                evalRunMapper, traceReceiptMapper, null, null, secretMasterKey);
    }

    public ReleaseBundleGateService(
            ModelDefinitionMapper modelDefinitionMapper,
            ModelProviderMapper modelProviderMapper,
            ModelConfigSnapshotMapper modelSnapshotMapper,
            ReleaseCandidateBundleMapper bundleMapper,
            EvalRunMapper evalRunMapper,
            AgentTraceReceiptMapper traceReceiptMapper,
            EvalCaseExecutor evalCaseExecutor,
            String secretMasterKey
    ) {
        this(modelDefinitionMapper, modelProviderMapper, modelSnapshotMapper, bundleMapper,
                evalRunMapper, traceReceiptMapper, evalCaseExecutor, null, secretMasterKey);
    }

    @Autowired
    public ReleaseBundleGateService(
            ModelDefinitionMapper modelDefinitionMapper,
            ModelProviderMapper modelProviderMapper,
            ModelConfigSnapshotMapper modelSnapshotMapper,
            ReleaseCandidateBundleMapper bundleMapper,
            EvalRunMapper evalRunMapper,
            AgentTraceReceiptMapper traceReceiptMapper,
            @Autowired(required = false) EvalCaseExecutor evalCaseExecutor,
            @Autowired(required = false) AgentAppService agentAppService,
            @Value("${cudx.security.secret-master-key:cudx-agent-platform-secret-key-2026-please-override-in-prod}")
            String secretMasterKey
    ) {
        this.modelDefinitionMapper = modelDefinitionMapper;
        this.modelProviderMapper = modelProviderMapper;
        this.modelSnapshotMapper = modelSnapshotMapper;
        this.bundleMapper = bundleMapper;
        this.evalRunMapper = evalRunMapper;
        this.traceReceiptMapper = traceReceiptMapper;
        this.evalCaseExecutor = evalCaseExecutor != null ? evalCaseExecutor : EvalCaseExecutor.FAIL_CLOSED_UNCONFIGURED;
        this.agentAppService = agentAppService;
        this.secretMasterKey = secretMasterKey;
    }

    /**
     * 面向管理端的模型配置快照脱敏视图（严禁包含加密或明文 apiKey）。
     */
    public record ModelConfigSnapshotSummaryVO(
            UUID id,
            String tenantId,
            UUID modelDefinitionId,
            Integer configRevision,
            UUID providerId,
            String providerType,
            String baseUrl,
            String modelName,
            String modelType,
            Boolean supportsToolCalling,
            Boolean supportsThinking,
            Integer contextWindow,
            Integer maxOutputTokens,
            Integer timeoutMs,
            Integer maxRetries,
            String configDigest,
            OffsetDateTime createdAt
    ) {
    }

    /**
     * 单条服务端评测用例定义。
     *
     * @param caseId          用例标识
     * @param promptInput     用户输入文本
     * @param expectedKeyword 期望输出断言关键词（非空；普通 JSON 节点未配专属用例时可由 JSON 必填字段契约替代）
     * @param variables       可选模板渲染变量（与生产运行时 {@code {{var}}} 变量渲染保持同源）
     * @param requireJson     是否要求输出必须为合法 JSON 对象（与生产受控提案节点 {@code outputJson} 校验同源）
     * @param requiredFields  当 {@code requireJson=true} 时必须存在且非空的字段名列表（与 {@code AiAgentNodeExecutor.requiredFields} 同源）
     * @param boundWorkflowNode 评测展开期绑定的工作流 AI 节点契约（服务端填充）
     * @param targetNodeId    可选的目标工作流节点 ID（非空时该用例仅绑定到指定节点，实现按节点独立输入与断言）
     */
    public record EvalCaseInput(
            String caseId,
            String promptInput,
            String expectedKeyword,
            Map<String, Object> variables,
            boolean requireJson,
            List<String> requiredFields,
            WorkflowAiNodeContractDTO boundWorkflowNode,
            String targetNodeId
    ) {
        /** 兼容 3 参数构造器。 */
        public EvalCaseInput(String caseId, String promptInput, String expectedKeyword) {
            this(caseId, promptInput, expectedKeyword, Map.of(), false, List.of(), null, null);
        }

        /** 兼容 4 参数构造器。 */
        public EvalCaseInput(String caseId, String promptInput, String expectedKeyword, Map<String, Object> variables) {
            this(caseId, promptInput, expectedKeyword, variables != null ? variables : Map.of(), false, List.of(), null, null);
        }

        /** 兼容 6 参数构造器。 */
        public EvalCaseInput(
                String caseId,
                String promptInput,
                String expectedKeyword,
                Map<String, Object> variables,
                boolean requireJson,
                List<String> requiredFields
        ) {
            this(caseId, promptInput, expectedKeyword, variables, requireJson, requiredFields, null, null);
        }

        /** 兼容 7 参数构造器。 */
        public EvalCaseInput(
                String caseId,
                String promptInput,
                String expectedKeyword,
                Map<String, Object> variables,
                boolean requireJson,
                List<String> requiredFields,
                WorkflowAiNodeContractDTO boundWorkflowNode
        ) {
            this(caseId, promptInput, expectedKeyword, variables, requireJson, requiredFields, boundWorkflowNode, null);
        }

        /** 构造绑定到指定工作流节点的专属评测用例（独立输入、变量与预期断言关键词）。 */
        public static EvalCaseInput forNode(
                String targetNodeId,
                String caseId,
                String promptInput,
                String expectedKeyword
        ) {
            return new EvalCaseInput(caseId, promptInput, expectedKeyword, Map.of(), false, List.of(), null, targetNodeId);
        }
    }

    /**
     * 单条评测用例执行结果。
     */
    public record EvalCaseOutcome(
            String caseId,
            boolean passed,
            String actualOutput,
            String reason
    ) {
    }

    /**
     * 服务端驱动的门禁评测执行请求。
     */
    public record ExecuteEvalCommand(
            List<EvalCaseInput> cases,
            double threshold
    ) {
    }

    /**
     * 服务端真实评测执行器扩展点（按不可变模型快照与 Prompt 快照执行用例集）。
     */
    public interface EvalCaseExecutor {

        /**
         * 默认 fail-closed 执行器：未装配真实候选模型评测执行器时一律拒绝通过，
         * 严禁仅靠拼接 Prompt 与输入字符串冒充真实模型推理通过门禁。
         */
        EvalCaseExecutor FAIL_CLOSED_UNCONFIGURED = (bundle, modelCfg, evalCase) -> new EvalCaseOutcome(
                evalCase.caseId(),
                false,
                "",
                "未装配真实候选模型评测执行器（EvalCaseExecutor），按 fail-closed 拒绝通过"
        );

        /**
         * 使用候选包冻结的不可变模型配置与 Prompt 快照执行单条评测用例。
         */
        EvalCaseOutcome executeCase(
                ReleaseCandidateBundleEntity bundle,
                ModelRuntimeConfig snapshotModelConfig,
                EvalCaseInput evalCase
        );

        /**
         * 使用候选包冻结的不可变模型配置与完整冻结 Agent 运行时配置（systemPrompt / userPromptTemplate / modelParams）
         * 执行单条评测用例，确保评测与实际运行共享同一套执行配置。
         */
        default EvalCaseOutcome executeCaseWithRuntimeConfig(
                ReleaseCandidateBundleEntity bundle,
                ModelRuntimeConfig snapshotModelConfig,
                AgentAppRuntimeConfig frozenAgentConfig,
                EvalCaseInput evalCase
        ) {
            return executeCase(bundle, snapshotModelConfig, evalCase);
        }
    }

    /**
     * 创建不可变候选发布包请求。
     */
    public record CreateBundleCommand(
            String tenantId,
            String pilotCode,
            UUID agentAppId,
            UUID agentAppVersionId,
            UUID workflowDefinitionId,
            Integer workflowVersion,
            UUID modelDefinitionId,
            String promptSnapshot,
            String actionContractDigest
    ) {
    }

    /**
     * 记录首版评测结果请求。
     */
    public record RecordEvalCommand(
            int totalCases,
            int passedCases,
            double threshold,
            String detailJson
    ) {
    }

    /**
     * 冻结当前模型及供应商配置为不可变快照（同 {@code (model_definition_id, config_revision)} 幂等复用）。
     *
     * @param tenantId          租户 ID
     * @param modelDefinitionId 模型定义 ID
     * @return 不可变模型配置快照实体
     */
    @Transactional(rollbackFor = Exception.class)
    public ModelConfigSnapshotEntity freezeModelSnapshot(String tenantId, UUID modelDefinitionId) {
        ModelDefinitionEntity model = modelDefinitionMapper.selectOne(
                new LambdaQueryWrapper<ModelDefinitionEntity>()
                        .eq(ModelDefinitionEntity::getTenantId, tenantId)
                        .eq(ModelDefinitionEntity::getId, modelDefinitionId));
        if (model == null) {
            // 模型定义不存在
            throw BusinessException.of(PlatformAdminErrorCode.MODEL_NOT_FOUND);
        }
        ModelProviderEntity provider = modelProviderMapper.selectById(model.getProviderId());
        if (provider == null) {
            // 模型所属供应商不存在
            throw BusinessException.of(PlatformAdminErrorCode.MODEL_PROVIDER_NOT_FOUND);
        }
        String configDigest = computeModelAndProviderDigest(model, provider);
        int rev = model.getConfigRevision() != null ? model.getConfigRevision() : 1;
        ModelConfigSnapshotEntity existing = modelSnapshotMapper.selectOne(
                new LambdaQueryWrapper<ModelConfigSnapshotEntity>()
                        .eq(ModelConfigSnapshotEntity::getModelDefinitionId, modelDefinitionId)
                        .eq(ModelConfigSnapshotEntity::getConfigRevision, rev));
        if (existing != null) {
            // 若供应商地址/密钥/超时或模型参数原地修改导致摘要变化，严禁复用旧快照，自动递增修订号并冻结新快照
            if (configDigest.equalsIgnoreCase(safe(existing.getConfigDigest()))) {
                return existing;
            }
            rev = rev + 1;
            modelDefinitionMapper.update(new LambdaUpdateWrapper<ModelDefinitionEntity>()
                    .eq(ModelDefinitionEntity::getId, model.getId())
                    .set(ModelDefinitionEntity::getConfigRevision, rev)
                    .set(ModelDefinitionEntity::getUpdatedAt, OffsetDateTime.now()));
        }

        ModelConfigSnapshotEntity snap = new ModelConfigSnapshotEntity();
        snap.setId(UuidV7Util.nextId());
        snap.setTenantId(tenantId);
        snap.setModelDefinitionId(model.getId());
        snap.setConfigRevision(rev);
        snap.setProviderId(provider.getId());
        snap.setProviderType(safe(provider.getProviderType()));
        snap.setBaseUrl(safe(provider.getBaseUrl()));
        snap.setApiKeyEnc(safe(provider.getApiKey()));
        snap.setModelName(safe(model.getModelName()));
        snap.setModelType(safe(model.getModelType()));
        snap.setSupportsToolCalling(Boolean.TRUE.equals(model.getSupportsToolCalling()));
        snap.setSupportsThinking(Boolean.TRUE.equals(model.getSupportsThinking()));
        snap.setContextWindow(model.getContextWindow() != null ? model.getContextWindow() : 32768);
        snap.setMaxOutputTokens(model.getMaxOutputTokens());
        snap.setTimeoutMs(provider.getTimeoutMs() != null ? provider.getTimeoutMs() : 30000);
        snap.setMaxRetries(provider.getMaxRetries() != null ? provider.getMaxRetries() : 2);
        snap.setConfigDigest(configDigest);
        modelSnapshotMapper.insert(snap);
        return snap;
    }

    /**
     * 按不可变快照 ID 查询面向管理端的脱敏快照摘要（不包含任何密钥字段）。
     *
     * @param snapshotId 模型配置快照 ID
     * @param tenantId   租户 ID
     * @return 脱敏后的快照摘要
     */
    public ModelConfigSnapshotSummaryVO getModelSnapshotSummary(UUID snapshotId, String tenantId) {
        ModelConfigSnapshotEntity snap = modelSnapshotMapper.selectOne(
                new LambdaQueryWrapper<ModelConfigSnapshotEntity>()
                        .eq(ModelConfigSnapshotEntity::getId, snapshotId)
                        .eq(ModelConfigSnapshotEntity::getTenantId, tenantId));
        if (snap == null) {
            // 模型配置快照不存在
            throw BusinessException.of(PlatformAdminErrorCode.MODEL_SNAPSHOT_NOT_FOUND);
        }
        return new ModelConfigSnapshotSummaryVO(
                snap.getId(),
                snap.getTenantId(),
                snap.getModelDefinitionId(),
                snap.getConfigRevision(),
                snap.getProviderId(),
                snap.getProviderType(),
                snap.getBaseUrl(),
                snap.getModelName(),
                snap.getModelType(),
                snap.getSupportsToolCalling(),
                snap.getSupportsThinking(),
                snap.getContextWindow(),
                snap.getMaxOutputTokens(),
                snap.getTimeoutMs(),
                snap.getMaxRetries(),
                snap.getConfigDigest(),
                snap.getCreatedAt()
        );
    }

    /**
     * 按不可变快照 ID 解析历史模型与供应商运行时配置（仅限内部运行时契约调用，含解密后凭据）。
     *
     * @param snapshotId 模型配置快照 ID
     * @param tenantId   租户 ID
     * @return 运行期完整模型配置
     */
    public ModelRuntimeConfig resolveRuntimeConfigBySnapshot(UUID snapshotId, String tenantId) {
        ModelConfigSnapshotEntity snap = modelSnapshotMapper.selectOne(
                new LambdaQueryWrapper<ModelConfigSnapshotEntity>()
                        .eq(ModelConfigSnapshotEntity::getId, snapshotId)
                        .eq(ModelConfigSnapshotEntity::getTenantId, tenantId));
        if (snap == null) {
            // 模型配置快照不存在
            throw BusinessException.of(PlatformAdminErrorCode.MODEL_SNAPSHOT_NOT_FOUND);
        }
        String plainApiKey = SecretCryptoUtil.decrypt(snap.getApiKeyEnc(), secretMasterKey);
        return new ModelRuntimeConfig(
                snap.getModelDefinitionId(),
                snap.getProviderId(),
                "snapshot-rev-" + snap.getConfigRevision(),
                ModelProviderType.parseOrDefault(snap.getProviderType()),
                snap.getBaseUrl(),
                plainApiKey,
                snap.getModelName(),
                snap.getModelName(),
                ModelType.parseOrDefault(snap.getModelType()),
                Boolean.TRUE.equals(snap.getSupportsToolCalling()),
                Boolean.TRUE.equals(snap.getSupportsThinking()),
                snap.getContextWindow() != null ? snap.getContextWindow() : 32768,
                Map.of(),
                snap.getMaxOutputTokens()
        );
    }

    /**
     * 冻结并创建一份不可变候选发布包（自动冻结模型配置快照并计算全链路指纹）。
     */
    @Transactional(rollbackFor = Exception.class)
    public ReleaseCandidateBundleEntity createCandidateBundle(CreateBundleCommand cmd, String operator) {
        if (cmd == null || cmd.pilotCode() == null || cmd.pilotCode().isBlank()) {
            // 试点编码 pilotCode 不能为空
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_PILOT_CODE_REQUIRED);
        }
        String tenantId = cmd.tenantId() != null && !cmd.tenantId().isBlank() ? cmd.tenantId().trim() : "default";
        String pilotCode = cmd.pilotCode().trim();
        // P0：所有通过发布门禁创建的候选发布包（不以 pilot_ 前缀豁免，彻底消除与工作流侧受控动作判定的双轨漂移）
        // 一律强制冻结完整不可变版本指针，禁止创建缺少 Agent 版本、工作流版本或模型定义的残缺包
        if (cmd.agentAppId() == null || cmd.agentAppVersionId() == null) {
            // 候选发布包必须同时冻结 agentAppId 与 agentAppVersionId
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_AGENT_FROZEN_REQUIRED);
        }
        if (cmd.workflowDefinitionId() == null || cmd.workflowVersion() == null || cmd.workflowVersion() <= 0) {
            // 候选发布包必须同时冻结 workflowDefinitionId 与有效 workflowVersion
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_WORKFLOW_FROZEN_REQUIRED);
        }
        if (cmd.modelDefinitionId() == null) {
            // 候选发布包必须指定 modelDefinitionId 以冻结不可变模型快照
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_MODEL_REQUIRED);
        }
        ModelConfigSnapshotEntity modelSnap = freezeModelSnapshot(tenantId, cmd.modelDefinitionId());

        Integer maxVer = bundleMapper.selectMaxVersion(tenantId, pilotCode);
        int nextVer = (maxVer != null ? maxVer : 0) + 1;
        String fingerprint = computeBundleFingerprint(cmd, modelSnap);

        OffsetDateTime now = OffsetDateTime.now();
        ReleaseCandidateBundleEntity bundle = new ReleaseCandidateBundleEntity();
        bundle.setId(UuidV7Util.nextId());
        bundle.setTenantId(tenantId);
        bundle.setPilotCode(pilotCode);
        bundle.setBundleVersion(nextVer);
        bundle.setAgentAppId(cmd.agentAppId());
        bundle.setAgentAppVersionId(cmd.agentAppVersionId());
        bundle.setWorkflowDefinitionId(cmd.workflowDefinitionId());
        bundle.setWorkflowVersion(cmd.workflowVersion());
        bundle.setModelDefinitionId(modelSnap.getModelDefinitionId());
        bundle.setModelSnapshotId(modelSnap.getId());
        bundle.setModelConfigRevision(modelSnap.getConfigRevision());
        bundle.setPromptSnapshot(safe(cmd.promptSnapshot()));
        bundle.setActionContractDigest(safe(cmd.actionContractDigest()));
        bundle.setBundleFingerprint(fingerprint);
        bundle.setStatus(ReleaseBundleStatus.CANDIDATE.name());
        if (operator != null && !operator.isBlank()) {
            bundle.setCreatedBy(operator.trim());
        }
        bundleMapper.insert(bundle);
        return bundle;
    }

    /**
     * 服务端驱动执行候选发布包评测用例集（使用冻结的不可变模型快照与 Prompt 快照真实执行并计算通过率）。
     *
     * @param tenantId 调用租户 ID（强制对象级租户隔离校验）
     * @param bundleId 候选发布包 ID
     * @param cmd      评测用例集与通过率门槛
     * @param operator 执行人
     * @return 评测记录实体
     */
    @Transactional(rollbackFor = Exception.class)
    public EvalRunEntity executeEvalSuite(String tenantId, UUID bundleId, ExecuteEvalCommand cmd, String operator) {
        ReleaseCandidateBundleEntity bundle = requireBundleLockedForTenant(bundleId, tenantId);
        assertRequiredFrozenVersionsPresent(bundle);
        ModelRuntimeConfig modelCfg = resolveRuntimeConfigBySnapshot(bundle.getModelSnapshotId(), bundle.getTenantId());

        // P0-2：优先加载服务端按 pilotCode 托管的黄金评测套件，并显式固化服务端权威来源标记（managed=true/false），
        // 严禁在执行期依赖 caseId 字符串前缀猜测来源，杜绝调用方构造带 :: 前缀的追加用例冒充托管必测用例
        List<ResolvedEvalCase> effectiveCases = resolveEffectiveEvalCases(bundle.getPilotCode(), cmd);
        double effectiveThreshold = Math.max(MIN_GATE_THRESHOLD, cmd != null ? cmd.threshold() : MIN_GATE_THRESHOLD);

        // P0-2：若候选包绑定了冻结 Agent 版本，强制解析同一份不可变 Agent 运行时配置（解析失败直接 409 阻断，严禁退回包内静态 Prompt）
        AgentAppRuntimeConfig frozenAgentConfig = resolveFrozenAgentConfigFailClosed(bundle);

        // P0：从候选包绑定的工作流发布版本读取生产 AI 节点契约（全量校验所有 AI_AGENT 节点 Agent 绑定一致性并按节点展开）
        List<ResolvedEvalCase> contractAlignedCases =
                applyWorkflowNodeContractsFailClosed(bundle, frozenAgentConfig, effectiveCases);

        int total = contractAlignedCases.size();
        int passedCount = 0;
        int managedTotal = 0;
        int managedPassed = 0;
        Map<String, int[]> nodePassStats = new LinkedHashMap<>();
        Map<String, int[]> nodeManagedPassStats = new LinkedHashMap<>();
        List<Map<String, Object>> details = new ArrayList<>(total);
        for (ResolvedEvalCase resolved : contractAlignedCases) {
            EvalCaseInput evalCase = resolved.input();
            boolean isManaged = resolved.managed();
            if (isManaged) {
                managedTotal++;
            }
            String boundNodeId = evalCase.boundWorkflowNode() != null && evalCase.boundWorkflowNode().nodeId() != null
                    ? evalCase.boundWorkflowNode().nodeId() : null;
            if (boundNodeId != null) {
                nodePassStats.computeIfAbsent(boundNodeId, k -> new int[2])[0]++;
                if (isManaged) {
                    nodeManagedPassStats.computeIfAbsent(boundNodeId, k -> new int[2])[0]++;
                }
            }
            EvalCaseOutcome outcome = evalCaseExecutor.executeCaseWithRuntimeConfig(
                    bundle, modelCfg, frozenAgentConfig, evalCase);
            boolean casePassed = outcome != null && outcome.passed();
            if (casePassed) {
                passedCount++;
                if (isManaged) {
                    managedPassed++;
                }
                if (boundNodeId != null) {
                    nodePassStats.get(boundNodeId)[1]++;
                    if (isManaged) {
                        nodeManagedPassStats.get(boundNodeId)[1]++;
                    }
                }
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("evalSource", "SERVER_EXECUTED");
            item.put("gateRuleVersion", CURRENT_GATE_RULE_VERSION);
            item.put("managedSuite", isManaged);
            if (boundNodeId != null) {
                item.put("workflowNodeId", boundNodeId);
            }
            item.put("suiteThreshold", effectiveThreshold);
            item.put("caseId", evalCase.caseId());
            item.put("passed", casePassed);
            item.put("actualOutput", outcome != null ? safe(outcome.actualOutput()) : "");
            item.put("reason", outcome != null ? safe(outcome.reason()) : "无执行结果");
            details.add(item);
        }
        // 四重独立门禁：总通过率、全局托管通过率、每节点总通过率、以及每节点独立的托管必测通过率均必须 >= effectiveThreshold！
        boolean managedSuitePassed = managedTotal == 0
                || (((double) managedPassed / managedTotal) >= effectiveThreshold);
        boolean allWorkflowNodesPassed = true;
        for (int[] stats : nodePassStats.values()) {
            if (stats[0] > 0 && ((double) stats[1] / stats[0]) < effectiveThreshold) {
                allWorkflowNodesPassed = false;
                break;
            }
        }
        boolean allWorkflowNodesManagedPassed = true;
        for (int[] stats : nodeManagedPassStats.values()) {
            if (stats[0] > 0 && ((double) stats[1] / stats[0]) < effectiveThreshold) {
                allWorkflowNodesManagedPassed = false;
                break;
            }
        }
        String detailJson = toSimpleJsonArray(details);
        return persistEvalRunLocked(bundle, total, passedCount, effectiveThreshold,
                managedSuitePassed && allWorkflowNodesPassed && allWorkflowNodesManagedPassed, detailJson, operator);
    }

    /** 服务端已定权来源的评测用例（managed 由服务端组装时唯一确定，绝不信任调用方 caseId 文本）。 */
    private record ResolvedEvalCase(EvalCaseInput input, boolean managed) {
    }

    /**
     * 组装并定权本次门禁生效的评测用例集：托管试点黄金套件不可替换删减，额外请求用例强制标记为非托管来源。
     *
     * @param pilotCode 试点编码
     * @param cmd       评测执行命令
     * @return 带服务端权威来源标记的评测用例列表
     */
    private List<ResolvedEvalCase> resolveEffectiveEvalCases(String pilotCode, ExecuteEvalCommand cmd) {
        List<EvalCaseInput> managed = pilotCode != null ? MANAGED_PILOT_SUITES.get(pilotCode.trim()) : null;
        List<EvalCaseInput> requested = (cmd != null && cmd.cases() != null) ? cmd.cases() : List.of();
        for (EvalCaseInput c : requested) {
            if (c == null || c.promptInput() == null || c.promptInput().isBlank()
                    || c.expectedKeyword() == null || c.expectedKeyword().isBlank()) {
                // 评测用例缺少输入内容或期望断言关键词（expectedKeyword），禁止空断言通过门禁
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_CASE_FIELDS_REQUIRED);
            }
        }
        List<ResolvedEvalCase> combined = new ArrayList<>();
        if (managed != null && !managed.isEmpty()) {
            for (EvalCaseInput m : managed) {
                combined.add(new ResolvedEvalCase(m, true));
            }
            // 若调用方额外提供了扩展用例，则追加执行并强制标记 managed=false（托管黄金用例不可被替换、删减或冒充）
            for (EvalCaseInput extra : requested) {
                boolean dup = combined.stream().anyMatch(m -> m.input().caseId().equals(extra.caseId()));
                if (!dup) {
                    combined.add(new ResolvedEvalCase(extra, false));
                }
            }
        } else {
            for (EvalCaseInput c : requested) {
                combined.add(new ResolvedEvalCase(c, false));
            }
        }
        if (combined.size() < MIN_GATE_CASES) {
            // 评测门禁至少需要 {0} 条有效用例（当前仅 {1} 条），禁止单条简单用例通过门禁
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_MIN_CASES_REQUIRED,
                    MIN_GATE_CASES, combined.size());
        }
        return combined;
    }

    /**
     * 读取候选包绑定工作流版本的 AI 节点契约，全量校验流程内所有 {@code AI_AGENT} 节点与发布包冻结 Agent 的一致性，
     * 并按匹配节点分别展开评测用例（透传服务端权威 {@code managed} 来源标记）；工作流契约查询失败时按 fail-closed 阻断评测。
     *
     * @param bundle            候选发布包实体
     * @param frozenAgentConfig 冻结 Agent 运行期配置
     * @param cases             已定权来源的评测用例列表
     * @return 按工作流 AI 节点契约展开对齐后的评测用例列表
     */
    private List<ResolvedEvalCase> applyWorkflowNodeContractsFailClosed(
            ReleaseCandidateBundleEntity bundle,
            AgentAppRuntimeConfig frozenAgentConfig,
            List<ResolvedEvalCase> cases
    ) {
        if (bundle.getWorkflowDefinitionId() == null || bundle.getWorkflowVersion() == null
                || workflowInternalClient == null) {
            return cases;
        }
        List<WorkflowAiNodeContractDTO> contracts;
        try {
            R<List<WorkflowAiNodeContractDTO>> resp = workflowInternalClient.listAiNodeContracts(
                    bundle.getWorkflowDefinitionId(), bundle.getWorkflowVersion(), bundle.getTenantId());
            if (resp == null || resp.code() != 0 || resp.data() == null) {
                String msg = resp != null && resp.message() != null ? resp.message() : "返回为空";
                // 无法加载候选包绑定工作流版本（{0} v{1}）的 AI 节点契约，按 fail-closed 阻断评测：{2}
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_LOAD_FAILED,
                        bundle.getWorkflowDefinitionId(), bundle.getWorkflowVersion(), msg);
            }
            contracts = resp.data();
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            // 查询工作流版本 AI 节点契约服务不可用，按 fail-closed 阻断评测：{0}
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_UNAVAILABLE, ex.getMessage());
        }
        if (contracts.isEmpty()) {
            return cases;
        }

        // P0：单冻结 Agent 发布包在生产中会向流程内全部 AI_AGENT 节点透传同一份 agentAppVersionId，
        // 且生产 AiAgentNodeExecutor 强要求节点至少配置 agentAppId 或 agentAppCode 之一；
        // 因此必须在筛选节点之前对 contracts 全集（含受控节点与普通 AI_AGENT 节点）强校验非空与一致性！
        for (WorkflowAiNodeContractDTO node : contracts) {
            if (node == null) {
                continue;
            }
            boolean hasAgentId = node.agentAppId() != null;
            boolean hasAgentCode = node.agentAppCode() != null && !node.agentAppCode().isBlank();
            if (!hasAgentId && !hasAgentCode) {
                // 工作流节点（{0}）未配置关联的 agentAppId 或 agentAppCode，生产执行将失败，拒绝评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_UNCONFIGURED, safe(node.nodeId()));
            }
            if (bundle.getAgentAppId() != null && hasAgentId
                    && !bundle.getAgentAppId().equals(node.agentAppId())) {
                // 工作流节点（{0}）配置的 agentAppId={1} 与候选发布包冻结的 agentAppId={2} 不一致，拒绝评测以防上线后版本归属校验失败
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_ID_MISMATCH,
                        safe(node.nodeId()), node.agentAppId(), bundle.getAgentAppId());
            }
            if (frozenAgentConfig != null && frozenAgentConfig.appCode() != null
                    && !frozenAgentConfig.appCode().isBlank()
                    && hasAgentCode
                    && !frozenAgentConfig.appCode().trim().equalsIgnoreCase(node.agentAppCode().trim())) {
                // 工作流节点（{0}）配置的 agentAppCode={1} 与候选发布包冻结的 agentAppCode={2} 不一致，拒绝评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_CODE_MISMATCH,
                        safe(node.nodeId()), node.agentAppCode(), frozenAgentConfig.appCode());
            }
        }

        // P0：单冻结 Agent 一致性校验已覆盖 contracts 全集，因此工作流中全部 AI_AGENT 节点（含受控节点、配 ID 节点及仅配 agentAppCode 的普通节点）
        // 在生产中均会使用该冻结版本，必须全部纳入逐节点评测，严禁过滤漏评！
        List<WorkflowAiNodeContractDTO> targetNodes = contracts.stream()
                .filter(c -> c != null)
                .toList();

        // P1：按 targetNodeId 分离节点专属用例与通用用例，校验显式指定的 targetNodeId 必须存在
        java.util.Set<String> validNodeIds = new java.util.LinkedHashSet<>();
        for (WorkflowAiNodeContractDTO node : targetNodes) {
            if (node.nodeId() != null && !node.nodeId().isBlank()) {
                validNodeIds.add(node.nodeId().trim());
            }
        }
        Map<String, List<ResolvedEvalCase>> nodeSpecificCases = new LinkedHashMap<>();
        List<ResolvedEvalCase> generalCases = new ArrayList<>();
        for (ResolvedEvalCase resolved : cases) {
            String targetId = resolved.input().targetNodeId();
            if (targetId != null && !targetId.isBlank()) {
                String trimmedId = targetId.trim();
                if (!validNodeIds.contains(trimmedId)) {
                    // 评测用例（{0}）指定的目标节点 targetNodeId={1} 不存在于绑定工作流版本的 AI_AGENT 节点中
                    throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_TARGET_NODE_NOT_FOUND,
                            safe(resolved.input().caseId()), trimmedId);
                }
                nodeSpecificCases.computeIfAbsent(trimmedId, k -> new ArrayList<>()).add(resolved);
            } else {
                generalCases.add(resolved);
            }
        }

        // P0/P1：多匹配节点按节点分别展开评测用例；普通节点优先使用自身专属用例（独立输入与预期断言），
        // 未配专属用例且开启 JSON 必填字段契约时，不再强加受控提案关键字（如 APPROVED_OK），改由 JSON 必填字段契约判定
        boolean multiNode = targetNodes.size() > 1;
        List<ResolvedEvalCase> merged = new ArrayList<>(cases.size() * targetNodes.size());
        for (WorkflowAiNodeContractDTO node : targetNodes) {
            String trimmedNodeId = node.nodeId() != null ? node.nodeId().trim() : "";
            List<ResolvedEvalCase> dedicated = nodeSpecificCases.getOrDefault(trimmedNodeId, List.of());
            List<ResolvedEvalCase> nodeCases;
            boolean usingDedicatedOnly = false;
            if (node.controlledProposalOnly()) {
                // 受控提案节点始终保留全部通用/托管必测用例，并叠加绑定到该节点的专属用例
                nodeCases = new ArrayList<>(generalCases.size() + dedicated.size());
                nodeCases.addAll(generalCases);
                nodeCases.addAll(dedicated);
            } else if (!dedicated.isEmpty()) {
                // 普通节点若配置了专属用例，则只执行专属用例（使用自身输入与预期断言，不被受控提案用例污染）
                nodeCases = dedicated;
                usingDedicatedOnly = true;
            } else {
                nodeCases = generalCases;
            }
            if (nodeCases.isEmpty()) {
                // 工作流节点（{0}）未分配任何评测用例，禁止跳过节点通过发布门禁
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NODE_NO_EVAL_CASES, safe(node.nodeId()));
            }

            boolean nodeRequireJson = node.controlledProposalOnly() || node.outputJson();
            for (ResolvedEvalCase resolved : nodeCases) {
                EvalCaseInput c = resolved.input();
                java.util.LinkedHashSet<String> allFields = new java.util.LinkedHashSet<>();
                // 受控提案节点叠加托管套件的受控提案必需字段；普通 AI_AGENT 节点严格以自身生产配置（outputJson + requiredFields）为准
                if (node.controlledProposalOnly() && c.requiredFields() != null) {
                    for (String f : c.requiredFields()) {
                        if (f != null && !f.isBlank()) {
                            allFields.add(f.trim());
                        }
                    }
                }
                if (node.requiredFields() != null) {
                    for (String field : node.requiredFields()) {
                        if (field != null && !field.isBlank()) {
                            allFields.add(field.trim());
                        }
                    }
                }
                boolean effectiveRequireJson = node.controlledProposalOnly()
                        ? (c.requireJson() || nodeRequireJson)
                        : node.outputJson();
                // P1：仅对复用的服务端托管受控用例（managed=true）免除受控提案关键字（如 APPROVED_OK），
                // 改由同源 WorkflowAiOutputContractValidator 严格校验 JSON 结构与全部 requiredFields 非空；
                // 调用方显式提交的通用用例（managed=false）完整保留其 expectedKeyword 断言
                String effectiveExpectedKeyword = (!node.controlledProposalOnly()
                        && !usingDedicatedOnly
                        && resolved.managed()
                        && effectiveRequireJson
                        && !allFields.isEmpty())
                        ? ""
                        : c.expectedKeyword();
                String caseId = multiNode && !trimmedNodeId.isEmpty()
                        ? trimmedNodeId + "::" + c.caseId()
                        : c.caseId();
                merged.add(new ResolvedEvalCase(
                        new EvalCaseInput(
                                caseId,
                                c.promptInput(),
                                effectiveExpectedKeyword,
                                c.variables(),
                                effectiveRequireJson,
                                List.copyOf(allFields),
                                node,
                                c.targetNodeId()
                        ),
                        resolved.managed()
                ));
            }
        }
        return merged;
    }

    /**
     * 所有进入发布门禁的候选发布包（无论 {@code pilotCode} 是否带 {@code pilot_} 前缀）在评测、激活、回退及新实例生效查询前
     * 一律强校验不可变冻结指针（Agent 版本、工作流版本、模型快照）齐全，彻底消除发布控制面与工作流侧判定规则漂移。
     */
    public void assertRequiredFrozenVersionsPresent(ReleaseCandidateBundleEntity bundle) {
        if (bundle == null) {
            return;
        }
        if (bundle.getAgentAppId() == null || bundle.getAgentAppVersionId() == null) {
            // 候选发布包缺少冻结的 agentAppId 或 agentAppVersionId，禁止评测、激活或回退
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_MISSING_FROZEN_AGENT);
        }
        if (bundle.getWorkflowDefinitionId() == null || bundle.getWorkflowVersion() == null
                || bundle.getWorkflowVersion() <= 0) {
            // 候选发布包缺少冻结的 workflowDefinitionId 或 workflowVersion，禁止评测、激活或回退
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_MISSING_FROZEN_WORKFLOW);
        }
        if (bundle.getModelSnapshotId() == null) {
            // 候选发布包缺少不可变模型配置快照 modelSnapshotId，禁止评测、激活或回退
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_MISSING_FROZEN_MODEL_SNAPSHOT);
        }
    }

    /**
     * 按 fail-closed 策略加载候选发布包绑定的冻结 Agent 版本运行期配置，缺失或加载失败直接阻断评测。
     *
     * @param bundle 候选发布包实体
     * @return 冻结 Agent 运行期配置，未绑定 Agent 或测试环境未注入服务时返回 {@code null}
     */
    private AgentAppRuntimeConfig resolveFrozenAgentConfigFailClosed(ReleaseCandidateBundleEntity bundle) {
        if (bundle.getAgentAppId() == null || bundle.getAgentAppVersionId() == null) {
            return null;
        }
        if (agentAppService == null) {
            // 测试环境未注入 AgentAppService 时保持兼容；生产 Spring 容器中 AgentAppService 必存在
            return null;
        }
        try {
            AgentAppRuntimeConfig agentCfg = agentAppService.resolveRuntimeConfigByVersion(
                    bundle.getAgentAppId(), bundle.getAgentAppVersionId(), bundle.getTenantId());
            if (agentCfg == null) {
                // 候选包绑定的冻结 Agent 版本（{0}）不存在，拒绝退回静态 Prompt 执行评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_FROZEN_AGENT_VERSION_MISSING,
                        bundle.getAgentAppVersionId());
            }
            return agentCfg;
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            // 无法加载候选包绑定的冻结 Agent 版本（{0}），按 fail-closed 阻断评测：{1}
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_FROZEN_AGENT_VERSION_LOAD_FAILED,
                    bundle.getAgentAppVersionId(), ex.getMessage());
        }
    }

    /**
     * 对指定候选发布包记录门禁评测结果（兼容无显式租户参数调用）。
     */
    @Transactional(rollbackFor = Exception.class)
    public EvalRunEntity recordEvalRun(UUID bundleId, RecordEvalCommand cmd, String operator) {
        return recordEvalRun(null, bundleId, cmd, operator);
    }

    /**
     * 对指定候选发布包记录门禁评测结果（带对象级租户校验）。
     */
    @Transactional(rollbackFor = Exception.class)
    public EvalRunEntity recordEvalRun(String tenantId, UUID bundleId, RecordEvalCommand cmd, String operator) {
        ReleaseCandidateBundleEntity bundle = requireBundleLockedForTenant(bundleId, tenantId);
        return persistEvalRunLocked(bundle, cmd.totalCases(), cmd.passedCases(), cmd.threshold(),
                cmd.detailJson() != null && !cmd.detailJson().isBlank() ? cmd.detailJson() : "[]", operator);
    }

    /**
     * 在已持有候选包行锁的事务内持久化评测结果（默认托管套件已通过）。
     *
     * @param bundle      已加锁的候选发布包
     * @param totalCases  总用例数
     * @param passedCases 通过用例数
     * @param threshold   门禁通过率阈值
     * @param detailJson  评测明细 JSON 数组字符串
     * @param operator    操作人
     * @return 持久化后的评测执行记录
     */
    private EvalRunEntity persistEvalRunLocked(
            ReleaseCandidateBundleEntity bundle,
            int totalCases,
            int passedCases,
            double threshold,
            String detailJson,
            String operator
    ) {
        return persistEvalRunLocked(bundle, totalCases, passedCases, threshold, true, detailJson, operator);
    }

    /**
     * 在已持有候选包行锁的事务内持久化评测结果并同步更新候选包评测状态（不覆盖已 ACTIVE 生效态）。
     *
     * @param bundle             已加锁的候选发布包
     * @param totalCases         总用例数
     * @param passedCases        通过用例数
     * @param threshold          门禁通过率阈值
     * @param managedSuitePassed 托管黄金套件及全工作流节点是否全部通过
     * @param detailJson         评测明细 JSON 数组字符串
     * @param operator           操作人
     * @return 持久化后的评测执行记录
     */
    private EvalRunEntity persistEvalRunLocked(
            ReleaseCandidateBundleEntity bundle,
            int totalCases,
            int passedCases,
            double threshold,
            boolean managedSuitePassed,
            String detailJson,
            String operator
    ) {
        double passRate = totalCases > 0 ? ((double) passedCases / totalCases) : 0.0;
        boolean passed = totalCases > 0 && passRate >= threshold && managedSuitePassed;

        EvalRunEntity evalRun = new EvalRunEntity();
        evalRun.setId(UuidV7Util.nextId());
        evalRun.setTenantId(bundle.getTenantId());
        evalRun.setBundleId(bundle.getId());
        evalRun.setBundleFingerprint(bundle.getBundleFingerprint());
        evalRun.setTotalCases(totalCases);
        evalRun.setPassedCases(passedCases);
        evalRun.setPassRate(passRate);
        evalRun.setThreshold(threshold);
        evalRun.setPassed(passed);
        evalRun.setDetailJson(detailJson);
        evalRun.setCreatedBy(operator);
        evalRun.setCreatedAt(OffsetDateTime.now());
        evalRunMapper.insertWithJsonb(evalRun);

        // P0-1：评测记录与生效状态独立更新！已处于 ACTIVE 的生效包重新评测时绝不覆盖其 ACTIVE 状态，避免试点瞬间查不到生效包
        LambdaUpdateWrapper<ReleaseCandidateBundleEntity> bundleUpdate = new LambdaUpdateWrapper<ReleaseCandidateBundleEntity>()
                .eq(ReleaseCandidateBundleEntity::getId, bundle.getId())
                .set(ReleaseCandidateBundleEntity::getLastEvalRunId, evalRun.getId())
                .set(ReleaseCandidateBundleEntity::getEvalPassRate, passRate)
                .set(ReleaseCandidateBundleEntity::getUpdatedAt, OffsetDateTime.now());
        if (!ReleaseBundleStatus.ACTIVE.name().equals(bundle.getStatus())) {
            bundleUpdate.set(ReleaseCandidateBundleEntity::getStatus,
                    passed ? ReleaseBundleStatus.EVAL_PASSED.name() : ReleaseBundleStatus.EVAL_FAILED.name());
        }
        bundleMapper.update(bundleUpdate);
        return evalRun;
    }

    /**
     * 试点唯一生效配置激活入口（兼容无显式租户参数调用）。
     */
    @Transactional(rollbackFor = Exception.class)
    public ReleaseCandidateBundleEntity activateBundle(UUID bundleId, boolean enforceNoDrift, String operator) {
        return activateBundle(null, bundleId, enforceNoDrift, operator);
    }

    /**
     * 试点唯一生效配置激活入口（带对象级租户校验）：强校验存在匹配当前不可变指纹且通过的评测记录，
     * 并检查上游模型配置是否发生漂移（同一 modelDefinitionId 被原地编辑导致修订号变化时拦截至新评测通过）。
     *
     * @param tenantId       调用租户 ID（非空时强校验与 Bundle 归属租户一致）
     * @param bundleId       待激活候选包 ID
     * @param enforceNoDrift 是否强制拦截模型配置漂移（新版本发布传 {@code true}，历史组合回退传 {@code false}）
     * @param operator       发布人
     * @return 激活后的包实体
     */
    @Transactional(rollbackFor = Exception.class)
    public ReleaseCandidateBundleEntity activateBundle(
            String tenantId,
            UUID bundleId,
            boolean enforceNoDrift,
            String operator
    ) {
        ReleaseCandidateBundleEntity bundle = requireBundleLockedForTenant(bundleId, tenantId);
        assertRequiredFrozenVersionsPresent(bundle);
        // 1. 强校验必须有绑定该 bundleId + bundleFingerprint 的通过评测记录（防止跨包复用或篡改参数后绕过门禁）
        EvalRunEntity passedEval = bundle.getLastEvalRunId() != null
                ? evalRunMapper.selectById(bundle.getLastEvalRunId())
                : null;
        if (passedEval == null
                || !Boolean.TRUE.equals(passedEval.getPassed())
                || !bundle.getId().equals(passedEval.getBundleId())
                || !bundle.getBundleFingerprint().equals(passedEval.getBundleFingerprint())) {
            // 候选发布包未通过匹配的评测门禁，禁止激活生效
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_GATE_NOT_PASSED);
        }
        // 强校验评测明细为服务端真实执行生成且门禁规则版本未过期
        verifyEvalRecordAuthenticityAndGateVersion(passedEval);

        // 2. 校验历史模型配置快照完整可加载
        ModelConfigSnapshotEntity snapshot = modelSnapshotMapper.selectById(bundle.getModelSnapshotId());
        if (snapshot == null) {
            // 候选发布包引用的不可变模型配置快照缺失，禁止激活
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_MODEL_SNAPSHOT_MISSING);
        }

        // 3. 新版本发布时校验模型与供应商配置均未发生原地漂移（防止改完模型或供应商地址/密钥却拿着旧评测发布）
        if (enforceNoDrift && bundle.getModelDefinitionId() != null) {
            ModelDefinitionEntity currentModel = modelDefinitionMapper.selectById(bundle.getModelDefinitionId());
            if (currentModel == null) {
                // 关联模型定义已删除，请重新冻结候选包并评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_MODEL_DELETED);
            }
            int currentRev = currentModel.getConfigRevision() != null ? currentModel.getConfigRevision() : 1;
            if (bundle.getModelConfigRevision() == null || currentRev != bundle.getModelConfigRevision()) {
                // 关联模型配置已发生变更（候选包修订={0}，当前最新修订={1}），旧评测已失效，请重新冻结候选包并完成评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_MODEL_REVISION_DRIFT,
                        bundle.getModelConfigRevision(), currentRev);
            }
            ModelProviderEntity currentProvider = modelProviderMapper.selectById(currentModel.getProviderId());
            if (currentProvider == null) {
                // 关联模型供应商已删除，请重新冻结候选包并评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_PROVIDER_DELETED);
            }
            String currentDigest = computeModelAndProviderDigest(currentModel, currentProvider);
            if (!currentDigest.equalsIgnoreCase(safe(snapshot.getConfigDigest()))) {
                // 关联模型或供应商配置（地址/密钥/参数）已发生变更，旧评测已失效，请重新冻结候选包并完成评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_PROVIDER_CONFIG_DRIFT);
            }
        }

        OffsetDateTime now = OffsetDateTime.now();
        // 将同试点原 ACTIVE 包退为 ROLLED_BACK（保证每个试点唯一生效包）
        bundleMapper.update(new LambdaUpdateWrapper<ReleaseCandidateBundleEntity>()
                .eq(ReleaseCandidateBundleEntity::getTenantId, bundle.getTenantId())
                .eq(ReleaseCandidateBundleEntity::getPilotCode, bundle.getPilotCode())
                .eq(ReleaseCandidateBundleEntity::getStatus, ReleaseBundleStatus.ACTIVE.name())
                .ne(ReleaseCandidateBundleEntity::getId, bundle.getId())
                .set(ReleaseCandidateBundleEntity::getStatus, ReleaseBundleStatus.ROLLED_BACK.name())
                .set(ReleaseCandidateBundleEntity::getUpdatedAt, now));

        bundleMapper.update(new LambdaUpdateWrapper<ReleaseCandidateBundleEntity>()
                .eq(ReleaseCandidateBundleEntity::getId, bundle.getId())
                .set(ReleaseCandidateBundleEntity::getStatus, ReleaseBundleStatus.ACTIVE.name())
                .set(ReleaseCandidateBundleEntity::getActivatedAt, now)
                .set(ReleaseCandidateBundleEntity::getActivatedBy, operator)
                .set(ReleaseCandidateBundleEntity::getUpdatedAt, now));

        return bundleMapper.selectById(bundle.getId());
    }

    /**
     * 组合回退至此前已验收通过的历史候选发布包（自动加载历史不可变模型快照，不影响在途实例）。
     */
    @Transactional(rollbackFor = Exception.class)
    public ReleaseCandidateBundleEntity rollbackToBundle(UUID targetBundleId, String operator) {
        return activateBundle(null, targetBundleId, false, operator);
    }

    /**
     * 组合回退至此前已验收通过的历史候选发布包（带对象级租户校验）。
     */
    @Transactional(rollbackFor = Exception.class)
    public ReleaseCandidateBundleEntity rollbackToBundle(String tenantId, UUID targetBundleId, String operator) {
        return activateBundle(tenantId, targetBundleId, false, operator);
    }

    /**
     * 结构化解析评测明细 JSONB，强校验每条记录均来自服务端真实评测执行器且门禁规则版本匹配当前基线
     * （避免字符串子串匹配受 PostgreSQL JSONB 空格格式化影响，或被模型输出文本伪造绕过）。
     *
     * @param passedEval 已通过的评测执行记录实体
     */
    private void verifyEvalRecordAuthenticityAndGateVersion(EvalRunEntity passedEval) {
        if (passedEval.getDetailJson() == null || passedEval.getDetailJson().isBlank()) {
            // 评测记录缺少服务端执行明细，禁止激活或回退
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_DETAIL_MISSING);
        }
        try {
            JsonNode root = jsonMapper.readTree(passedEval.getDetailJson());
            if (!root.isArray() || root.isEmpty()) {
                // 评测记录明细格式非法，禁止激活或回退
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_DETAIL_INVALID);
            }
            for (JsonNode item : root) {
                String source = item.path("evalSource").asText("");
                if (!"SERVER_EXECUTED".equals(source)) {
                    // 仅认可服务端真实模型评测执行器生成的门禁记录，禁止使用自报评测激活发布包
                    throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_SOURCE_UNTRUSTED);
                }
                String ruleVersion = item.path("gateRuleVersion").asText("");
                if (!CURRENT_GATE_RULE_VERSION.equals(ruleVersion)) {
                    // 历史评测记录的门禁规则版本已过期（当前={0}，要求={1}），请按最新工作流契约重新评测后再激活或回退
                    throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_GATE_VERSION_EXPIRED,
                            ruleVersion, CURRENT_GATE_RULE_VERSION);
                }
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            // 评测记录明细解析失败，禁止激活或回退：{0}
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_DETAIL_PARSE_FAILED, ex.getMessage());
        }
    }

    /**
     * 按主键加排他行锁（{@code SELECT FOR UPDATE}）加载候选发布包，并执行对象级租户归属校验。
     *
     * @param bundleId 候选发布包 ID
     * @param tenantId 调用方租户 ID（非空时强校验一致）
     * @return 已加锁的候选发布包实体
     */
    private ReleaseCandidateBundleEntity requireBundleLockedForTenant(UUID bundleId, String tenantId) {
        ReleaseCandidateBundleEntity bundle = bundleMapper.lockByIdForUpdate(bundleId);
        if (bundle == null) {
            // 候选发布包不存在
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NOT_FOUND);
        }
        if (tenantId != null && !tenantId.isBlank()
                && !tenantId.trim().equals(bundle.getTenantId())) {
            // 无权跨租户操作该候选发布包
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_CROSS_TENANT_FORBIDDEN);
        }
        return bundle;
    }

    /**
     * 将评测明细 Map 列表序列化为紧凑 JSON 数组字符串，供 JSONB 字段持久化。
     *
     * @param items 评测明细条目列表
     * @return JSON 数组字符串
     */
    private String toSimpleJsonArray(List<Map<String, Object>> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Map<String, Object> item = items.get(i);
            sb.append('{');
            int j = 0;
            for (Map.Entry<String, Object> e : item.entrySet()) {
                if (j++ > 0) {
                    sb.append(',');
                }
                sb.append('"').append(escapeJson(e.getKey())).append("\":");
                Object v = e.getValue();
                if (v instanceof Boolean || v instanceof Number) {
                    sb.append(v);
                } else {
                    sb.append('"').append(escapeJson(v != null ? String.valueOf(v) : "")).append('"');
                }
            }
            sb.append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    /**
     * 对 JSON 字符串值中的反斜杠、双引号及换行符进行转义。
     *
     * @param s 原始字符串
     * @return 转义后的安全字符串
     */
    private String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    /**
     * 查询指定试点当前唯一生效的配置包。
     */
    public ReleaseCandidateBundleEntity getActiveBundle(String tenantId, String pilotCode) {
        return bundleMapper.selectOne(new LambdaQueryWrapper<ReleaseCandidateBundleEntity>()
                .eq(ReleaseCandidateBundleEntity::getTenantId, tenantId)
                .eq(ReleaseCandidateBundleEntity::getPilotCode, pilotCode)
                .eq(ReleaseCandidateBundleEntity::getStatus, ReleaseBundleStatus.ACTIVE.name()));
    }

    /**
     * Run 启动时幂等登记 Trace 与实际执行版本关联（支持与回执补记乱序到达并自动合并）。
     */
    @Transactional(rollbackFor = Exception.class)
    public AgentTraceReceiptEntity registerTraceStart(
            String tenantId,
            String traceId,
            String runId,
            ReleaseCandidateBundleEntity activeBundle
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        AgentTraceReceiptEntity entity = new AgentTraceReceiptEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setTraceId(traceId);
        entity.setRunId(safe(runId));
        if (activeBundle != null) {
            entity.setBundleId(activeBundle.getId());
            entity.setAgentVersionId(activeBundle.getAgentAppVersionId());
            entity.setModelSnapshotId(activeBundle.getModelSnapshotId());
        }
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        traceReceiptMapper.upsertTraceStart(entity);
        return traceReceiptMapper.selectOne(new LambdaQueryWrapper<AgentTraceReceiptEntity>()
                .eq(AgentTraceReceiptEntity::getTenantId, tenantId)
                .eq(AgentTraceReceiptEntity::getTraceId, traceId));
    }

    /**
     * 动作确认生效后幂等补记 Trace 的 {@code actionId} 与 {@code externalReceiptId} 关联
     * （即使回执先于 Trace 启动登记到达也不会更新零行丢失，后续启动登记到达时自动合并）。
     */
    @Transactional(rollbackFor = Exception.class)
    public void patchTraceExternalReceipt(
            String tenantId,
            String traceId,
            UUID actionId,
            String externalReceiptId
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        AgentTraceReceiptEntity entity = new AgentTraceReceiptEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setTraceId(traceId);
        entity.setActionId(actionId);
        entity.setExternalReceiptId(safe(externalReceiptId));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        traceReceiptMapper.upsertTraceReceipt(entity);
    }

    /**
     * 计算模型定义与供应商关键配置（地址、密钥、能力标记、窗口与超时）的 SHA-256 摘要，用于激活期检测配置漂移。
     *
     * @param model    模型定义实体
     * @param provider 模型供应商实体
     * @return 十六进制 SHA-256 摘要
     */
    private String computeModelAndProviderDigest(ModelDefinitionEntity model, ModelProviderEntity provider) {
        // 拼接模型与供应商全部运行期敏感参数，任意一项被原地修改都会导致摘要变化
        String digestInput = model.getId() + "|" + provider.getId() + "|"
                + safe(provider.getProviderType()) + "|" + safe(provider.getBaseUrl()) + "|"
                + safe(provider.getApiKey()) + "|" + safe(model.getModelName()) + "|"
                + safe(model.getModelType()) + "|" + model.getSupportsToolCalling() + "|"
                + model.getSupportsThinking() + "|" + model.getContextWindow() + "|"
                + model.getMaxOutputTokens() + "|" + provider.getTimeoutMs() + "|" + provider.getMaxRetries();
        return ControlledActionTokenSigner.sha256Hex(digestInput);
    }

    /**
     * 计算候选发布包的不可变组合指纹（涵盖试点、Agent 版本、工作流版本、模型快照摘要、提示词快照与动作契约摘要）。
     *
     * @param cmd  候选包创建命令
     * @param snap 不可变模型配置快照
     * @return 十六进制 SHA-256 组合指纹
     */
    private String computeBundleFingerprint(CreateBundleCommand cmd, ModelConfigSnapshotEntity snap) {
        // 将所有冻结资产指针与内容摘要纳入指纹计算，确保评测记录与发布包严格一一绑定
        String raw = safe(cmd.pilotCode()) + "|"
                + (cmd.agentAppId() != null ? cmd.agentAppId() : "") + "|"
                + (cmd.agentAppVersionId() != null ? cmd.agentAppVersionId() : "") + "|"
                + (cmd.workflowDefinitionId() != null ? cmd.workflowDefinitionId() : "") + "|"
                + (cmd.workflowVersion() != null ? cmd.workflowVersion() : "") + "|"
                + snap.getModelDefinitionId() + "|"
                + snap.getId() + "|"
                + snap.getConfigRevision() + "|"
                + safe(snap.getConfigDigest()) + "|"
                + ControlledActionTokenSigner.sha256Hex(safe(cmd.promptSnapshot())) + "|"
                + safe(cmd.actionContractDigest());
        return ControlledActionTokenSigner.sha256Hex(raw);
    }

    /**
     * 空安全字符串转换，{@code null} 时返回空串。
     *
     * @param s 原始字符串
     * @return 非空字符串
     */
    private String safe(String s) {
        return s != null ? s : "";
    }
}
