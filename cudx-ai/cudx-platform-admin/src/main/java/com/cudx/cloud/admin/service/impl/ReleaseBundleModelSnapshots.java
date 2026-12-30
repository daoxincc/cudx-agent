package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.entity.ModelConfigSnapshotEntity;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.mapper.ModelConfigSnapshotMapper;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService.ModelConfigSnapshotSummaryVO;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.util.UuidV7Util;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 管理发布门禁使用的不可变模型快照及激活前的配置漂移检查。
 */
final class ReleaseBundleModelSnapshots {

    private final ModelDefinitionMapper modelDefinitionMapper;
    private final ModelProviderMapper modelProviderMapper;
    private final ModelConfigSnapshotMapper modelSnapshotMapper;
    private final String secretMasterKey;

    /**
     * 初始化模型快照所需的持久化与凭据解密依赖。
     *
     * @param modelDefinitionMapper 模型定义 Mapper
     * @param modelProviderMapper 模型供应商 Mapper
     * @param modelSnapshotMapper 模型快照 Mapper
     * @param secretMasterKey 凭据解密主密钥
     */
    ReleaseBundleModelSnapshots(ModelDefinitionMapper modelDefinitionMapper,
                                ModelProviderMapper modelProviderMapper,
                                ModelConfigSnapshotMapper modelSnapshotMapper,
                                String secretMasterKey) {
        this.modelDefinitionMapper = modelDefinitionMapper;
        this.modelProviderMapper = modelProviderMapper;
        this.modelSnapshotMapper = modelSnapshotMapper;
        this.secretMasterKey = secretMasterKey;
    }

    /**
     * 冻结当前模型及供应商配置为不可变快照（同 {@code (model_definition_id, config_revision)} 幂等复用）。
     *
     * @param tenantId          租户 ID
     * @param modelDefinitionId 模型定义 ID
     * @return 不可变模型配置快照实体
     */
    ModelConfigSnapshotEntity freezeModelSnapshot(String tenantId, UUID modelDefinitionId) {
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
            if (configDigest.equalsIgnoreCase(Objects.toString(existing.getConfigDigest(), ""))) {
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
        snap.setProviderType(Objects.toString(provider.getProviderType(), ""));
        snap.setBaseUrl(Objects.toString(provider.getBaseUrl(), ""));
        snap.setApiKeyEnc(Objects.toString(provider.getApiKey(), ""));
        snap.setModelName(Objects.toString(model.getModelName(), ""));
        snap.setModelType(Objects.toString(model.getModelType(), ""));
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
    ModelConfigSnapshotSummaryVO getModelSnapshotSummary(UUID snapshotId, String tenantId) {
        ModelConfigSnapshotEntity snap = requireSnapshot(snapshotId, tenantId);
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
    ModelRuntimeConfig resolveRuntimeConfigBySnapshot(UUID snapshotId, String tenantId) {
        ModelConfigSnapshotEntity snap = requireSnapshot(snapshotId, tenantId);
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
     * 检查候选包快照是否存在，并按发布策略检查当前配置是否漂移。
     *
     * @param bundle 已加锁的候选发布包
     * @param enforceNoDrift 是否要求模型及供应商配置与快照一致
     */
    void validateForActivation(ReleaseCandidateBundleEntity bundle, boolean enforceNoDrift) {
        ModelConfigSnapshotEntity snapshot = modelSnapshotMapper.selectById(bundle.getModelSnapshotId());
        if (snapshot == null) {
            // 候选发布包引用的不可变模型配置快照缺失，禁止激活
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_MODEL_SNAPSHOT_MISSING);
        }

        // 新发布校验当前配置，回退仍使用历史快照。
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
            if (!currentDigest.equalsIgnoreCase(Objects.toString(snapshot.getConfigDigest(), ""))) {
                // 关联模型或供应商配置（地址/密钥/参数）已发生变更，旧评测已失效，请重新冻结候选包并完成评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_PROVIDER_CONFIG_DRIFT);
            }
        }
    }

    /**
     * 按租户和主键加载模型快照。
     *
     * @param snapshotId 模型快照 ID
     * @param tenantId 租户 ID
     * @return 指定租户内的模型快照
     */
    private ModelConfigSnapshotEntity requireSnapshot(UUID snapshotId, String tenantId) {
        ModelConfigSnapshotEntity snap = modelSnapshotMapper.selectOne(
                new LambdaQueryWrapper<ModelConfigSnapshotEntity>()
                        .eq(ModelConfigSnapshotEntity::getId, snapshotId)
                        .eq(ModelConfigSnapshotEntity::getTenantId, tenantId));
        if (snap == null) {
            // 模型配置快照不存在
            throw BusinessException.of(PlatformAdminErrorCode.MODEL_SNAPSHOT_NOT_FOUND);
        }
        return snap;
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
                + Objects.toString(provider.getProviderType(), "") + "|" + Objects.toString(provider.getBaseUrl(), "") + "|"
                + Objects.toString(provider.getApiKey(), "") + "|" + Objects.toString(model.getModelName(), "") + "|"
                + Objects.toString(model.getModelType(), "") + "|" + model.getSupportsToolCalling() + "|"
                + model.getSupportsThinking() + "|" + model.getContextWindow() + "|"
                + model.getMaxOutputTokens() + "|" + provider.getTimeoutMs() + "|" + provider.getMaxRetries();
        return ControlledActionTokenSigner.sha256Hex(digestInput);
    }
}
