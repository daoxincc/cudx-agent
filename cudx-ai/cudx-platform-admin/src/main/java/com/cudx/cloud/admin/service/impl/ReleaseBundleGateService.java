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
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    public static final String STATUS_CANDIDATE = "CANDIDATE";
    public static final String STATUS_EVAL_PASSED = "EVAL_PASSED";
    public static final String STATUS_EVAL_FAILED = "EVAL_FAILED";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_ROLLED_BACK = "ROLLED_BACK";
    /** 服务端强制门禁最低通过率（禁止调用方传低阈值绕过门禁） */
    public static final double MIN_GATE_THRESHOLD = 0.9;

    private final ModelDefinitionMapper modelDefinitionMapper;
    private final ModelProviderMapper modelProviderMapper;
    private final ModelConfigSnapshotMapper modelSnapshotMapper;
    private final ReleaseCandidateBundleMapper bundleMapper;
    private final EvalRunMapper evalRunMapper;
    private final AgentTraceReceiptMapper traceReceiptMapper;
    private final EvalCaseExecutor evalCaseExecutor;
    private final AgentAppService agentAppService;
    private final String secretMasterKey;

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
     */
    public record EvalCaseInput(
            String caseId,
            String promptInput,
            String expectedKeyword
    ) {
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
            throw BusinessException.notFound("模型定义不存在");
        }
        ModelProviderEntity provider = modelProviderMapper.selectById(model.getProviderId());
        if (provider == null) {
            throw BusinessException.notFound("模型所属供应商不存在");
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
        snap.setCreatedAt(OffsetDateTime.now());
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
            throw BusinessException.notFound("模型配置快照不存在");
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
            throw BusinessException.notFound("模型配置快照不存在");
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
            throw BusinessException.badRequest("试点编码 pilotCode 不能为空");
        }
        String tenantId = cmd.tenantId() != null && !cmd.tenantId().isBlank() ? cmd.tenantId().trim() : "default";
        String pilotCode = cmd.pilotCode().trim();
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
        bundle.setStatus(STATUS_CANDIDATE);
        bundle.setCreatedBy(operator);
        bundle.setCreatedAt(now);
        bundle.setUpdatedAt(now);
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
        if (cmd == null || cmd.cases() == null || cmd.cases().isEmpty()) {
            throw BusinessException.badRequest("评测用例集不能为空");
        }
        // P0-2：强制校验门禁通过门槛不得低于服务端基线，且每条用例必须具备明确期望断言（禁止空关键词蒙混通过）
        double effectiveThreshold = Math.max(MIN_GATE_THRESHOLD, cmd.threshold());
        for (EvalCaseInput evalCase : cmd.cases()) {
            if (evalCase == null || evalCase.expectedKeyword() == null || evalCase.expectedKeyword().isBlank()) {
                throw BusinessException.badRequest("评测用例缺少明确的期望断言关键词（expectedKeyword），禁止空断言通过门禁");
            }
        }
        ReleaseCandidateBundleEntity bundle = requireBundleLockedForTenant(bundleId, tenantId);
        ModelRuntimeConfig modelCfg = resolveRuntimeConfigBySnapshot(bundle.getModelSnapshotId(), bundle.getTenantId());

        // P0-2：当候选包绑定了冻结 Agent 版本且控制面服务可用时，评测直接加载与运行时完全一致的冻结 Agent 系统提示词
        ReleaseCandidateBundleEntity evalBundleView = resolveRuntimeAlignedEvalBundle(bundle);

        int total = cmd.cases().size();
        int passedCount = 0;
        List<Map<String, Object>> details = new ArrayList<>(total);
        for (EvalCaseInput evalCase : cmd.cases()) {
            EvalCaseOutcome outcome = evalCaseExecutor.executeCase(evalBundleView, modelCfg, evalCase);
            if (outcome != null && outcome.passed()) {
                passedCount++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("evalSource", "SERVER_EXECUTED");
            item.put("suiteThreshold", effectiveThreshold);
            item.put("caseId", evalCase.caseId());
            item.put("passed", outcome != null && outcome.passed());
            item.put("actualOutput", outcome != null ? safe(outcome.actualOutput()) : "");
            item.put("reason", outcome != null ? safe(outcome.reason()) : "无执行结果");
            details.add(item);
        }
        String detailJson = toSimpleJsonArray(details);
        return persistEvalRunLocked(bundle, total, passedCount, effectiveThreshold, detailJson, operator);
    }

    private ReleaseCandidateBundleEntity resolveRuntimeAlignedEvalBundle(ReleaseCandidateBundleEntity bundle) {
        if (agentAppService == null || bundle.getAgentAppId() == null || bundle.getAgentAppVersionId() == null) {
            return bundle;
        }
        try {
            AgentAppRuntimeConfig agentCfg = agentAppService.resolveRuntimeConfigByVersion(
                    bundle.getAgentAppId(), bundle.getAgentAppVersionId(), bundle.getTenantId());
            if (agentCfg != null && agentCfg.systemPrompt() != null && !agentCfg.systemPrompt().isBlank()) {
                ReleaseCandidateBundleEntity copy = new ReleaseCandidateBundleEntity();
                copy.setId(bundle.getId());
                copy.setTenantId(bundle.getTenantId());
                copy.setPilotCode(bundle.getPilotCode());
                copy.setAgentAppId(bundle.getAgentAppId());
                copy.setAgentAppVersionId(bundle.getAgentAppVersionId());
                copy.setModelDefinitionId(bundle.getModelDefinitionId());
                copy.setModelSnapshotId(bundle.getModelSnapshotId());
                copy.setPromptSnapshot(agentCfg.systemPrompt());
                return copy;
            }
        } catch (Exception ex) {
            log.warn("Failed to align eval prompt with frozen agent version {} for bundle {}: {}",
                    bundle.getAgentAppVersionId(), bundle.getId(), ex.getMessage());
        }
        return bundle;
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

    private EvalRunEntity persistEvalRunLocked(
            ReleaseCandidateBundleEntity bundle,
            int totalCases,
            int passedCases,
            double threshold,
            String detailJson,
            String operator
    ) {
        double passRate = totalCases > 0 ? ((double) passedCases / totalCases) : 0.0;
        boolean passed = totalCases > 0 && passRate >= threshold;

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
        if (!STATUS_ACTIVE.equals(bundle.getStatus())) {
            bundleUpdate.set(ReleaseCandidateBundleEntity::getStatus, passed ? STATUS_EVAL_PASSED : STATUS_EVAL_FAILED);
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
        // 1. 强校验必须有绑定该 bundleId + bundleFingerprint 的通过评测记录
        EvalRunEntity passedEval = bundle.getLastEvalRunId() != null
                ? evalRunMapper.selectById(bundle.getLastEvalRunId())
                : null;
        if (passedEval == null
                || !Boolean.TRUE.equals(passedEval.getPassed())
                || !bundle.getId().equals(passedEval.getBundleId())
                || !bundle.getBundleFingerprint().equals(passedEval.getBundleFingerprint())) {
            throw new BusinessException(409, "候选发布包未通过匹配的评测门禁，禁止激活生效");
        }
        if (passedEval.getDetailJson() == null || !passedEval.getDetailJson().contains("\"SERVER_EXECUTED\"")) {
            throw new BusinessException(409, "仅认可服务端真实模型评测执行器生成的门禁记录，禁止使用自报评测激活发布包");
        }

        // 2. 校验历史模型配置快照完整可加载
        ModelConfigSnapshotEntity snapshot = modelSnapshotMapper.selectById(bundle.getModelSnapshotId());
        if (snapshot == null) {
            throw new BusinessException(409, "候选发布包引用的不可变模型配置快照缺失，禁止激活");
        }

        // 3. 新版本发布时校验模型与供应商配置均未发生原地漂移（防止改完模型或供应商地址/密钥却拿着旧评测发布）
        if (enforceNoDrift && bundle.getModelDefinitionId() != null) {
            ModelDefinitionEntity currentModel = modelDefinitionMapper.selectById(bundle.getModelDefinitionId());
            if (currentModel == null) {
                throw new BusinessException(409, "关联模型定义已删除，请重新冻结候选包并评测");
            }
            int currentRev = currentModel.getConfigRevision() != null ? currentModel.getConfigRevision() : 1;
            if (bundle.getModelConfigRevision() == null || currentRev != bundle.getModelConfigRevision()) {
                throw new BusinessException(409,
                        "关联模型配置已发生变更（候选包修订=" + bundle.getModelConfigRevision()
                                + "，当前最新修订=" + currentRev + "），旧评测已失效，请重新冻结候选包并完成评测");
            }
            ModelProviderEntity currentProvider = modelProviderMapper.selectById(currentModel.getProviderId());
            if (currentProvider == null) {
                throw new BusinessException(409, "关联模型供应商已删除，请重新冻结候选包并评测");
            }
            String currentDigest = computeModelAndProviderDigest(currentModel, currentProvider);
            if (!currentDigest.equalsIgnoreCase(safe(snapshot.getConfigDigest()))) {
                throw new BusinessException(409,
                        "关联模型或供应商配置（地址/密钥/参数）已发生变更，旧评测已失效，请重新冻结候选包并完成评测");
            }
        }

        OffsetDateTime now = OffsetDateTime.now();
        // 将同试点原 ACTIVE 包退为 ROLLED_BACK（保证每个试点唯一生效包）
        bundleMapper.update(new LambdaUpdateWrapper<ReleaseCandidateBundleEntity>()
                .eq(ReleaseCandidateBundleEntity::getTenantId, bundle.getTenantId())
                .eq(ReleaseCandidateBundleEntity::getPilotCode, bundle.getPilotCode())
                .eq(ReleaseCandidateBundleEntity::getStatus, STATUS_ACTIVE)
                .ne(ReleaseCandidateBundleEntity::getId, bundle.getId())
                .set(ReleaseCandidateBundleEntity::getStatus, STATUS_ROLLED_BACK)
                .set(ReleaseCandidateBundleEntity::getUpdatedAt, now));

        bundleMapper.update(new LambdaUpdateWrapper<ReleaseCandidateBundleEntity>()
                .eq(ReleaseCandidateBundleEntity::getId, bundle.getId())
                .set(ReleaseCandidateBundleEntity::getStatus, STATUS_ACTIVE)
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

    private ReleaseCandidateBundleEntity requireBundleLockedForTenant(UUID bundleId, String tenantId) {
        ReleaseCandidateBundleEntity bundle = bundleMapper.lockByIdForUpdate(bundleId);
        if (bundle == null) {
            throw BusinessException.notFound("候选发布包不存在");
        }
        if (tenantId != null && !tenantId.isBlank()
                && !tenantId.trim().equals(bundle.getTenantId())) {
            throw BusinessException.forbidden("无权跨租户操作该候选发布包");
        }
        return bundle;
    }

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
                .eq(ReleaseCandidateBundleEntity::getStatus, STATUS_ACTIVE));
    }

    /**
     * Run 启动时登记 Trace 与实际执行版本关联（此时外部回执尚未产生）。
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
        traceReceiptMapper.insert(entity);
        return entity;
    }

    /**
     * 动作确认生效后事后补记 Trace 的 {@code actionId} 与 {@code externalReceiptId} 关联。
     */
    @Transactional(rollbackFor = Exception.class)
    public void patchTraceExternalReceipt(
            String tenantId,
            String traceId,
            UUID actionId,
            String externalReceiptId
    ) {
        traceReceiptMapper.update(new LambdaUpdateWrapper<AgentTraceReceiptEntity>()
                .eq(AgentTraceReceiptEntity::getTenantId, tenantId)
                .eq(AgentTraceReceiptEntity::getTraceId, traceId)
                .set(AgentTraceReceiptEntity::getActionId, actionId)
                .set(AgentTraceReceiptEntity::getExternalReceiptId, safe(externalReceiptId))
                .set(AgentTraceReceiptEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    private String computeModelAndProviderDigest(ModelDefinitionEntity model, ModelProviderEntity provider) {
        String digestInput = model.getId() + "|" + provider.getId() + "|"
                + safe(provider.getProviderType()) + "|" + safe(provider.getBaseUrl()) + "|"
                + safe(provider.getApiKey()) + "|" + safe(model.getModelName()) + "|"
                + safe(model.getModelType()) + "|" + model.getSupportsToolCalling() + "|"
                + model.getSupportsThinking() + "|" + model.getContextWindow() + "|"
                + model.getMaxOutputTokens() + "|" + provider.getTimeoutMs() + "|" + provider.getMaxRetries();
        return ControlledActionTokenSigner.sha256Hex(digestInput);
    }

    private String computeBundleFingerprint(CreateBundleCommand cmd, ModelConfigSnapshotEntity snap) {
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

    private String safe(String s) {
        return s != null ? s : "";
    }
}
