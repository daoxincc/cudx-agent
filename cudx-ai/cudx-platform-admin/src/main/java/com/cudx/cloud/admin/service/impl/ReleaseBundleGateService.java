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
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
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

    private final ModelDefinitionMapper modelDefinitionMapper;
    private final ModelProviderMapper modelProviderMapper;
    private final ModelConfigSnapshotMapper modelSnapshotMapper;
    private final ReleaseCandidateBundleMapper bundleMapper;
    private final EvalRunMapper evalRunMapper;
    private final AgentTraceReceiptMapper traceReceiptMapper;
    private final String secretMasterKey;

    public ReleaseBundleGateService(
            ModelDefinitionMapper modelDefinitionMapper,
            ModelProviderMapper modelProviderMapper,
            ModelConfigSnapshotMapper modelSnapshotMapper,
            ReleaseCandidateBundleMapper bundleMapper,
            EvalRunMapper evalRunMapper,
            AgentTraceReceiptMapper traceReceiptMapper,
            @Value("${cudx.security.secret-master-key:cudx-agent-platform-secret-key-2026-please-override-in-prod}")
            String secretMasterKey
    ) {
        this.modelDefinitionMapper = modelDefinitionMapper;
        this.modelProviderMapper = modelProviderMapper;
        this.modelSnapshotMapper = modelSnapshotMapper;
        this.bundleMapper = bundleMapper;
        this.evalRunMapper = evalRunMapper;
        this.traceReceiptMapper = traceReceiptMapper;
        this.secretMasterKey = secretMasterKey;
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
        int rev = model.getConfigRevision() != null ? model.getConfigRevision() : 1;
        ModelConfigSnapshotEntity existing = modelSnapshotMapper.selectOne(
                new LambdaQueryWrapper<ModelConfigSnapshotEntity>()
                        .eq(ModelConfigSnapshotEntity::getModelDefinitionId, modelDefinitionId)
                        .eq(ModelConfigSnapshotEntity::getConfigRevision, rev));
        if (existing != null) {
            return existing;
        }
        ModelProviderEntity provider = modelProviderMapper.selectById(model.getProviderId());
        if (provider == null) {
            throw BusinessException.notFound("模型所属供应商不存在");
        }

        String digestInput = model.getId() + "|" + rev + "|" + provider.getId() + "|"
                + safe(provider.getProviderType()) + "|" + safe(provider.getBaseUrl()) + "|"
                + safe(provider.getApiKey()) + "|" + safe(model.getModelName()) + "|"
                + safe(model.getModelType()) + "|" + model.getSupportsToolCalling() + "|"
                + model.getSupportsThinking() + "|" + model.getContextWindow() + "|"
                + model.getMaxOutputTokens() + "|" + provider.getTimeoutMs() + "|" + provider.getMaxRetries();
        String configDigest = ControlledActionTokenSigner.sha256Hex(digestInput);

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
     * 按不可变快照 ID 解析历史模型与供应商运行时配置（不受后续原地编辑影响）。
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
     * 对指定候选发布包执行首版门禁评测并记录不可变指纹绑定。
     */
    @Transactional(rollbackFor = Exception.class)
    public EvalRunEntity recordEvalRun(UUID bundleId, RecordEvalCommand cmd, String operator) {
        ReleaseCandidateBundleEntity bundle = bundleMapper.lockByIdForUpdate(bundleId);
        if (bundle == null) {
            throw BusinessException.notFound("候选发布包不存在");
        }
        double passRate = cmd.totalCases() > 0 ? ((double) cmd.passedCases() / cmd.totalCases()) : 0.0;
        boolean passed = cmd.totalCases() > 0 && passRate >= cmd.threshold();

        EvalRunEntity evalRun = new EvalRunEntity();
        evalRun.setId(UuidV7Util.nextId());
        evalRun.setTenantId(bundle.getTenantId());
        evalRun.setBundleId(bundle.getId());
        evalRun.setBundleFingerprint(bundle.getBundleFingerprint());
        evalRun.setTotalCases(cmd.totalCases());
        evalRun.setPassedCases(cmd.passedCases());
        evalRun.setPassRate(passRate);
        evalRun.setThreshold(cmd.threshold());
        evalRun.setPassed(passed);
        evalRun.setDetailJson(cmd.detailJson() != null && !cmd.detailJson().isBlank() ? cmd.detailJson() : "[]");
        evalRun.setCreatedBy(operator);
        evalRun.setCreatedAt(OffsetDateTime.now());
        evalRunMapper.insertWithJsonb(evalRun);

        bundleMapper.update(new LambdaUpdateWrapper<ReleaseCandidateBundleEntity>()
                .eq(ReleaseCandidateBundleEntity::getId, bundle.getId())
                .set(ReleaseCandidateBundleEntity::getStatus, passed ? STATUS_EVAL_PASSED : STATUS_EVAL_FAILED)
                .set(ReleaseCandidateBundleEntity::getLastEvalRunId, evalRun.getId())
                .set(ReleaseCandidateBundleEntity::getEvalPassRate, passRate)
                .set(ReleaseCandidateBundleEntity::getUpdatedAt, OffsetDateTime.now()));
        return evalRun;
    }

    /**
     * 试点唯一生效配置激活入口：强校验存在匹配当前不可变指纹且通过的评测记录，
     * 并检查上游模型配置是否发生漂移（同一 modelDefinitionId 被原地编辑导致修订号变化时拦截至新评测通过）。
     *
     * @param bundleId       待激活候选包 ID
     * @param enforceNoDrift 是否强制拦截模型配置漂移（新版本发布传 {@code true}，历史组合回退传 {@code false}）
     * @param operator       发布人
     * @return 激活后的包实体
     */
    @Transactional(rollbackFor = Exception.class)
    public ReleaseCandidateBundleEntity activateBundle(UUID bundleId, boolean enforceNoDrift, String operator) {
        ReleaseCandidateBundleEntity bundle = bundleMapper.lockByIdForUpdate(bundleId);
        if (bundle == null) {
            throw BusinessException.notFound("候选发布包不存在");
        }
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

        // 2. 校验历史模型配置快照完整可加载
        ModelConfigSnapshotEntity snapshot = modelSnapshotMapper.selectById(bundle.getModelSnapshotId());
        if (snapshot == null) {
            throw new BusinessException(409, "候选发布包引用的不可变模型配置快照缺失，禁止激活");
        }

        // 3. 新版本发布时校验模型配置未发生原地漂移（防止改完模型配置却拿着旧评测发布）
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
        return activateBundle(targetBundleId, false, operator);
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
