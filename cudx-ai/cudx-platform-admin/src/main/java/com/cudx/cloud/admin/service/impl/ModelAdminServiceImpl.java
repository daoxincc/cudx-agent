package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.enums.ProviderHealthStatus;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.SafeRestClientFactory;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.security.UrlSafetyValidator;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 模型供应商与模型定义管理服务。
 * <p>
 * 读写 PostgreSQL {@code platform_admin} Schema，提供 OpenAI 兼容与本地 Ollama 的全生命周期配置维护、
 * 连通性探活、本地模型自动发现同步，以及面向运行期引擎与检索服务的动态模型解析能力；
 * 远程协议探活与模型发现委托给 {@link ModelProviderProbeClient}，运行期配置装配委托给
 * {@link ModelRuntimeConfigAssembler}。
 */
@Service
public class ModelAdminServiceImpl implements ModelAdminService {

    private final ModelProviderMapper providerMapper;
    private final ModelDefinitionMapper definitionMapper;
    private final String secretMasterKey;
    private final ModelProviderProbeClient probeClient;

    /**
     * 构造模型管理业务服务实现类。
     *
     * @param providerMapper   模型供应商 Mapper
     * @param definitionMapper 模型定义 Mapper
     * @param secretMasterKey  凭据静态加密主密钥
     */
    public ModelAdminServiceImpl(
            ModelProviderMapper providerMapper,
            ModelDefinitionMapper definitionMapper,
            @Value("${cudx.security.secret-master-key:cudx-agent-platform-secret-key-2026-please-override-in-prod}")
            String secretMasterKey) {
        this.providerMapper = providerMapper;
        this.definitionMapper = definitionMapper;
        this.secretMasterKey = secretMasterKey;
        this.probeClient = new ModelProviderProbeClient(SafeRestClientFactory.create(false), secretMasterKey);
    }

    /**
     * 按当前租户查询所有模型供应商列表（API Key 已脱敏）。
     *
     * @return 脱敏后的供应商列表
     */
    @Override
    public List<Map<String, Object>> listProviders() {
        return providerMapper.selectMaskedProviders(requireTenantId());
    }

    /**
     * 新增模型供应商配置（API Key 经 AES-256-GCM 静态加密后落盘，并对服务地址执行安全校验）。
     *
     * @param cmd 模型供应商保存命令
     * @return 新建模型供应商主键 ID
     */
    @Override
    @DataChangeAudit("新增模型供应商")
    public UUID createProvider(SaveProviderCommand cmd) {
        String tenantId = requireTenantId();
        validateProviderCommand(cmd);
        UUID id = UuidV7Util.nextId();
        ModelProviderEntity entity = new ModelProviderEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setName(cmd.name().trim());
        entity.setProviderType(ModelProviderType.parseOrDefault(cmd.providerType()).name());
        entity.setBaseUrl(cmd.baseUrl().trim());
        entity.setHealthCheckPath(ModelProviderProbeClient.normalizeHealthCheckPath(cmd.healthCheckPath()));
        entity.setApiKey(SecretCryptoUtil.encrypt(cmd.apiKey(), secretMasterKey));
        entity.setTimeoutMs(ModelRuntimeConfigAssembler.normalizePositive(
                cmd.timeoutMs(), ModelRuntimeConfigAssembler.DEFAULT_TIMEOUT_MS));
        entity.setMaxRetries(ModelRuntimeConfigAssembler.normalizeNonNegative(
                cmd.maxRetries(), ModelRuntimeConfigAssembler.DEFAULT_MAX_RETRIES));
        entity.setEnabled(true);
        entity.setHealthStatus(ProviderHealthStatus.UNKNOWN.name());
        providerMapper.insert(entity);
        return id;
    }

    /**
     * 更新当前租户下指定模型供应商配置；若未传入新 API Key 则保留原有加密凭据。
     *
     * @param providerId 供应商主键 ID
     * @param cmd        模型供应商保存命令
     */
    @Override
    @DataChangeAudit(value = "编辑模型供应商", snapshot = true)
    public void updateProvider(UUID providerId, SaveProviderCommand cmd) {
        String tenantId = requireTenantId();
        validateProviderCommand(cmd);
        ModelProviderEntity existing = requireProvider(providerId, tenantId);
        existing.setName(cmd.name().trim());
        existing.setProviderType(ModelProviderType.parseOrDefault(cmd.providerType()).name());
        existing.setBaseUrl(cmd.baseUrl().trim());
        existing.setHealthCheckPath(ModelProviderProbeClient.normalizeHealthCheckPath(cmd.healthCheckPath()));
        if (cmd.apiKey() != null && !cmd.apiKey().isBlank()) {
            existing.setApiKey(SecretCryptoUtil.encrypt(cmd.apiKey().trim(), secretMasterKey));
        }
        existing.setTimeoutMs(ModelRuntimeConfigAssembler.normalizePositive(
                cmd.timeoutMs(), ModelRuntimeConfigAssembler.DEFAULT_TIMEOUT_MS));
        existing.setMaxRetries(ModelRuntimeConfigAssembler.normalizeNonNegative(
                cmd.maxRetries(), ModelRuntimeConfigAssembler.DEFAULT_MAX_RETRIES));
        providerMapper.updateById(existing);
        // 供应商配置变更（baseUrl / apiKey / timeout 等）同步递增下属模型修订号，使旧评测指纹失效
        definitionMapper.update(new LambdaUpdateWrapper<ModelDefinitionEntity>()
                .eq(ModelDefinitionEntity::getTenantId, tenantId)
                .eq(ModelDefinitionEntity::getProviderId, providerId)
                .setSql("config_revision = config_revision + 1")
                .set(ModelDefinitionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 切换当前租户下指定模型供应商的启用状态。
     *
     * @param providerId 供应商主键 ID
     * @param enabled    目标启用状态
     */
    @Override
    @DataChangeAudit(value = "切换模型供应商启用状态", snapshot = true)
    public void toggleProviderEnabled(UUID providerId, boolean enabled) {
        String tenantId = requireTenantId();
        requireProvider(providerId, tenantId);
        providerMapper.update(new LambdaUpdateWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId)
                .set(ModelProviderEntity::getEnabled, enabled)
                .set(ModelProviderEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 对指定模型供应商发起轻量连通性探活，并刷新数据库健康状态与检测时间。
     *
     * @param providerId 供应商主键 ID
     * @return 探活结果
     */
    @Override
    public ProviderHealthResult testProviderConnection(UUID providerId) {
        String tenantId = requireTenantId();
        ModelProviderEntity provider = requireProvider(providerId, tenantId);
        ProviderHealthResult result = probeClient.probeProvider(provider);
        markProviderHealth(providerId, tenantId, result.healthStatus());
        return result;
    }

    /**
     * 删除当前租户下指定模型供应商，并在应用层事务内级联清理其名下的模型定义。
     *
     * @param providerId 供应商主键 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除模型供应商及关联模型", snapshot = true)
    public void deleteProvider(UUID providerId) {
        String tenantId = requireTenantId();
        requireProvider(providerId, tenantId);
        definitionMapper.delete(new LambdaQueryWrapper<ModelDefinitionEntity>()
                .eq(ModelDefinitionEntity::getProviderId, providerId)
                .eq(ModelDefinitionEntity::getTenantId, tenantId));
        providerMapper.delete(new LambdaQueryWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId));
    }

    /**
     * 按当前租户查询所有已配置的模型定义（按默认模型优先排序）。
     *
     * @return 模型定义及关联供应商信息列表
     */
    @Override
    public List<Map<String, Object>> listModels() {
        return definitionMapper.selectModelsWithProvider(requireTenantId());
    }

    /**
     * 新增模型定义；若设为默认模型，会自动取消当前租户同用途下的其他默认标记。
     *
     * @param cmd 模型定义保存命令
     * @return 新建模型定义主键 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新增模型配置")
    public UUID createModel(SaveModelCommand cmd) {
        String tenantId = requireTenantId();
        requireProvider(cmd.providerId(), tenantId);
        return insertModelEntity(tenantId, cmd);
    }

    /**
     * 更新当前租户下指定模型定义配置；若设为默认模型，自动取消同用途其他默认标记。
     *
     * @param modelId 模型定义主键 ID
     * @param cmd     模型定义保存命令
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "编辑模型配置", snapshot = true)
    public void updateModel(UUID modelId, SaveModelCommand cmd) {
        String tenantId = requireTenantId();
        ModelDefinitionEntity existing = requireModel(modelId, tenantId);
        requireProvider(cmd.providerId(), tenantId);
        String type = ModelType.parseOrDefault(cmd.modelType()).name();
        if (cmd.isDefault()) {
            clearDefaultForType(tenantId, type);
        }
        String display = (cmd.displayName() == null || cmd.displayName().isBlank())
                ? cmd.modelName().trim() : cmd.displayName().trim();
        existing.setProviderId(cmd.providerId());
        existing.setModelName(cmd.modelName().trim());
        existing.setDisplayName(display);
        existing.setModelType(type);
        existing.setSupportsToolCalling(cmd.supportsToolCalling());
        existing.setSupportsThinking(cmd.supportsThinking());
        existing.setContextWindow(ModelRuntimeConfigAssembler.normalizePositive(
                cmd.contextWindow(), ModelRuntimeConfigAssembler.DEFAULT_CONTEXT_WINDOW));
        Integer maxOutputTokens = ModelRuntimeConfigAssembler.normalizeOptionalPositive(cmd.maxOutputTokens());
        existing.setMaxOutputTokens(maxOutputTokens);
        existing.setInputPricePer1k(ModelRuntimeConfigAssembler.normalizePrice(cmd.inputPricePer1k()));
        existing.setOutputPricePer1k(ModelRuntimeConfigAssembler.normalizePrice(cmd.outputPricePer1k()));
        existing.setCachedPricePer1k(ModelRuntimeConfigAssembler.normalizePrice(cmd.cachedPricePer1k()));
        existing.setCurrency(ModelRuntimeConfigAssembler.normalizeCurrency(cmd.currency()));
        existing.setRateLimitRpm(ModelRuntimeConfigAssembler.normalizeNonNegative(cmd.rateLimitRpm(), 0));
        existing.setRateLimitTpm(ModelRuntimeConfigAssembler.normalizeNonNegative(cmd.rateLimitTpm(), 0));
        existing.setDefaultModel(cmd.isDefault());
        existing.setConfigRevision((existing.getConfigRevision() != null ? existing.getConfigRevision() : 1) + 1);
        definitionMapper.updateById(existing);
        if (maxOutputTokens == null) {
            // 显式清空最大输出 Token 限制，绕过 MyBatis-Plus 默认非空更新策略
            definitionMapper.update(new LambdaUpdateWrapper<ModelDefinitionEntity>()
                    .eq(ModelDefinitionEntity::getId, existing.getId())
                    .eq(ModelDefinitionEntity::getTenantId, tenantId)
                    .set(ModelDefinitionEntity::getMaxOutputTokens, null));
        }
    }

    /**
     * 切换当前租户下指定模型定义的启用状态。
     *
     * @param modelId 模型定义主键 ID
     * @param enabled 目标启用状态
     */
    @Override
    @DataChangeAudit(value = "切换模型启用状态", snapshot = true)
    public void toggleModelEnabled(UUID modelId, boolean enabled) {
        String tenantId = requireTenantId();
        requireModel(modelId, tenantId);
        definitionMapper.update(new LambdaUpdateWrapper<ModelDefinitionEntity>()
                .eq(ModelDefinitionEntity::getId, modelId)
                .eq(ModelDefinitionEntity::getTenantId, tenantId)
                .set(ModelDefinitionEntity::getEnabled, enabled)
                .set(ModelDefinitionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 将指定模型设为当前租户同用途下的唯一默认模型。
     *
     * @param modelId 模型定义主键 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "设置默认模型", snapshot = true)
    public void setDefaultModel(UUID modelId) {
        String tenantId = requireTenantId();
        ModelDefinitionEntity model = requireModel(modelId, tenantId);
        clearDefaultForType(tenantId, model.getModelType());
        definitionMapper.update(new LambdaUpdateWrapper<ModelDefinitionEntity>()
                .eq(ModelDefinitionEntity::getId, modelId)
                .eq(ModelDefinitionEntity::getTenantId, tenantId)
                .set(ModelDefinitionEntity::getDefaultModel, true)
                .set(ModelDefinitionEntity::getEnabled, true)
                .set(ModelDefinitionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 删除当前租户下指定模型定义。
     *
     * @param modelId 模型定义主键 ID
     */
    @Override
    @DataChangeAudit(value = "删除模型配置", snapshot = true)
    public void deleteModel(UUID modelId) {
        String tenantId = requireTenantId();
        int deleted = definitionMapper.delete(new LambdaQueryWrapper<ModelDefinitionEntity>()
                .eq(ModelDefinitionEntity::getId, modelId)
                .eq(ModelDefinitionEntity::getTenantId, tenantId));
        if (deleted == 0) {
            // 模型定义不存在或无权操作
            throw BusinessException.of(PlatformAdminErrorCode.MODEL_NOT_FOUND_OR_FORBIDDEN);
        }
    }

    /**
     * 调用本地 Ollama {@code /api/tags} 接口，自动发现并同步当前租户未入库的本地模型。
     *
     * @param providerId 供应商主键 ID
     * @return 同步完成的模型名称列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("同步本地模型列表")
    public List<String> syncOllamaModels(UUID providerId) {
        String tenantId = requireTenantId();
        ModelProviderEntity provider = providerMapper.selectOne(new LambdaQueryWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId)
                .eq(ModelProviderEntity::getProviderType, ModelProviderType.OLLAMA.name()));
        if (provider == null || provider.getBaseUrl() == null || provider.getBaseUrl().isBlank()) {
            // 未找到当前租户下对应的本地模型供应商
            throw BusinessException.of(PlatformAdminErrorCode.LOCAL_PROVIDER_NOT_FOUND);
        }
        Map<String, RemoteModelItem> models = probeClient.fetchOllamaModels(provider);
        for (RemoteModelItem model : models.values()) {
            String name = model.modelName();
            Long count = definitionMapper.selectCount(new LambdaQueryWrapper<ModelDefinitionEntity>()
                    .eq(ModelDefinitionEntity::getTenantId, tenantId)
                    .eq(ModelDefinitionEntity::getProviderId, providerId)
                    .eq(ModelDefinitionEntity::getModelName, name));
            if (count == null || count == 0) {
                insertModelEntity(tenantId, new SaveModelCommand(
                        providerId, name, name + " (Ollama)", model.modelType(),
                        model.supportsToolCalling(), model.supportsThinking(),
                        ModelRuntimeConfigAssembler.DEFAULT_CONTEXT_WINDOW,
                        BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "CNY", 0, 0, false));
            } else {
                definitionMapper.update(new LambdaUpdateWrapper<ModelDefinitionEntity>()
                        .eq(ModelDefinitionEntity::getTenantId, tenantId)
                        .eq(ModelDefinitionEntity::getProviderId, providerId)
                        .eq(ModelDefinitionEntity::getModelName, name)
                        .set(ModelDefinitionEntity::getModelType, model.modelType())
                        .set(ModelDefinitionEntity::getSupportsToolCalling, model.supportsToolCalling())
                        .set(ModelDefinitionEntity::getSupportsThinking, model.supportsThinking())
                        .set(ModelDefinitionEntity::getUpdatedAt, OffsetDateTime.now()));
            }
        }
        markProviderHealth(providerId, tenantId, ProviderHealthStatus.UP.name());
        return new ArrayList<>(models.keySet());
    }

    /**
     * 拉取指定供应商远程可用的模型列表（同时支持 OpenAI 兼容协议、Ollama 与 TEI），
     * 并结合当前租户已入库模型标记 {@code imported} 状态，供前端弹窗搜索勾选导入。
     *
     * @param providerId 供应商主键 ID
     * @return 远程模型项列表
     */
    @Override
    public List<RemoteModelItem> fetchRemoteModels(UUID providerId) {
        String tenantId = requireTenantId();
        ModelProviderEntity provider = requireProvider(providerId, tenantId);
        Set<String> existingNames = queryExistingModelNames(tenantId, providerId);
        List<RemoteModelItem> items = probeClient.fetchRemoteModels(provider, existingNames);
        markProviderHealth(providerId, tenantId, ProviderHealthStatus.UP.name());
        return items;
    }

    /**
     * 批量导入用户勾选的模型定义（幂等：当前供应商下已存在同名模型时自动跳过）。
     *
     * @param providerId 供应商主键 ID
     * @param models     待导入的模型命令列表
     * @return 本次实际新增导入的模型名称列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("批量导入模型定义")
    public List<String> importModels(UUID providerId, List<ImportModelCommand> models) {
        String tenantId = requireTenantId();
        requireProvider(providerId, tenantId);
        if (models == null || models.isEmpty()) {
            // 请至少勾选一个要导入的模型
            throw BusinessException.of(PlatformAdminErrorCode.IMPORT_MODEL_REQUIRED);
        }
        Set<String> existingNames = queryExistingModelNames(tenantId, providerId);

        List<String> imported = new ArrayList<>();
        for (ImportModelCommand item : models) {
            if (item == null || item.modelName() == null || item.modelName().isBlank()) {
                continue;
            }
            String modelName = item.modelName().trim();
            if (!existingNames.add(modelName)) {
                continue;
            }
            String displayName = (item.displayName() == null || item.displayName().isBlank())
                    ? modelName : item.displayName().trim();
            String modelType = ModelType.parseOrDefault(item.modelType()).name();
            insertModelEntity(tenantId, new SaveModelCommand(
                    providerId,
                    modelName,
                    displayName,
                    modelType,
                    item.supportsToolCalling(),
                    item.supportsThinking(),
                    ModelRuntimeConfigAssembler.DEFAULT_CONTEXT_WINDOW,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    "CNY",
                    0,
                    0,
                    false
            ));
            imported.add(modelName);
        }
        return imported;
    }

    /**
     * 按租户解析运行期模型完整配置（仅供内部微服务调用，自动解密 API Key）。
     *
     * @param modelDefinitionId 模型定义主键 ID（为空时回退默认对话模型）
     * @param tenantId          租户标识
     * @return 运行期模型配置
     */
    @Override
    public ModelRuntimeConfig resolveRuntimeConfig(UUID modelDefinitionId, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 租户标识不能为空
            throw BusinessException.of(PlatformAdminErrorCode.TENANT_ID_REQUIRED);
        }
        String normalizedTenant = tenantId.trim();
        List<Map<String, Object>> rows = modelDefinitionId != null
                ? definitionMapper.selectRuntimeConfigById(normalizedTenant, modelDefinitionId)
                : definitionMapper.selectDefaultRuntimeConfigByType(normalizedTenant, ModelType.CHAT.name());
        if (rows == null || rows.isEmpty()) {
            throw new IllegalStateException("No enabled chat model found for tenant: " + normalizedTenant);
        }
        return ModelRuntimeConfigAssembler.toRuntimeConfig(rows.getFirst(), secretMasterKey);
    }

    /**
     * 按租户与模型用途类型解析默认启用的运行期模型配置（CHAT / EMBEDDING / RERANK）。
     *
     * @param modelType 模型用途类型
     * @param tenantId  租户标识
     * @return 运行期模型配置
     */
    @Override
    public ModelRuntimeConfig resolveDefaultRuntimeConfigByType(ModelType modelType, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 租户标识不能为空
            throw BusinessException.of(PlatformAdminErrorCode.TENANT_ID_REQUIRED);
        }
        ModelType targetType = modelType != null ? modelType : ModelType.CHAT;
        String normalizedTenant = tenantId.trim();
        List<Map<String, Object>> rows =
                definitionMapper.selectDefaultRuntimeConfigByType(normalizedTenant, targetType.name());
        if (rows == null || rows.isEmpty()) {
            // 未找到当前租户下已启用的 {0} 模型
            throw BusinessException.of(PlatformAdminErrorCode.ENABLED_MODEL_NOT_FOUND_BY_TYPE, targetType.name());
        }
        return ModelRuntimeConfigAssembler.toRuntimeConfig(rows.getFirst(), secretMasterKey);
    }

    /**
     * 内部写入模型定义记录（避免同类自调用绕过事务/审计代理）。
     *
     * @param tenantId 租户标识
     * @param cmd      模型定义保存命令
     * @return 新建模型定义的主键 ID
     */
    private UUID insertModelEntity(String tenantId, SaveModelCommand cmd) {
        String type = ModelType.parseOrDefault(cmd.modelType()).name();
        if (cmd.isDefault()) {
            clearDefaultForType(tenantId, type);
        }
        UUID id = UuidV7Util.nextId();
        String display = (cmd.displayName() == null || cmd.displayName().isBlank())
                ? cmd.modelName().trim() : cmd.displayName().trim();
        ModelDefinitionEntity entity = new ModelDefinitionEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setProviderId(cmd.providerId());
        entity.setModelName(cmd.modelName().trim());
        entity.setDisplayName(display);
        entity.setModelType(type);
        entity.setSupportsToolCalling(cmd.supportsToolCalling());
        entity.setSupportsThinking(cmd.supportsThinking());
        entity.setContextWindow(ModelRuntimeConfigAssembler.normalizePositive(
                cmd.contextWindow(), ModelRuntimeConfigAssembler.DEFAULT_CONTEXT_WINDOW));
        entity.setMaxOutputTokens(ModelRuntimeConfigAssembler.normalizeOptionalPositive(cmd.maxOutputTokens()));
        entity.setInputPricePer1k(ModelRuntimeConfigAssembler.normalizePrice(cmd.inputPricePer1k()));
        entity.setOutputPricePer1k(ModelRuntimeConfigAssembler.normalizePrice(cmd.outputPricePer1k()));
        entity.setCachedPricePer1k(ModelRuntimeConfigAssembler.normalizePrice(cmd.cachedPricePer1k()));
        entity.setCurrency(ModelRuntimeConfigAssembler.normalizeCurrency(cmd.currency()));
        entity.setRateLimitRpm(ModelRuntimeConfigAssembler.normalizeNonNegative(cmd.rateLimitRpm(), 0));
        entity.setRateLimitTpm(ModelRuntimeConfigAssembler.normalizeNonNegative(cmd.rateLimitTpm(), 0));
        entity.setDefaultModel(cmd.isDefault());
        entity.setEnabled(true);
        entity.setConfigRevision(1);
        definitionMapper.insert(entity);
        return id;
    }

    /**
     * 刷新指定供应商的健康状态与最近探活时间。
     *
     * @param providerId   供应商主键 ID
     * @param tenantId     租户标识
     * @param healthStatus 目标健康状态编码
     */
    private void markProviderHealth(UUID providerId, String tenantId, String healthStatus) {
        OffsetDateTime now = OffsetDateTime.now();
        providerMapper.update(new LambdaUpdateWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId)
                .set(ModelProviderEntity::getHealthStatus, healthStatus)
                .set(ModelProviderEntity::getLastCheckedAt, now)
                .set(ModelProviderEntity::getUpdatedAt, now));
    }

    /**
     * 查询指定供应商下当前租户已入库的全部模型名称集合。
     *
     * @param tenantId   租户标识
     * @param providerId 供应商主键 ID
     * @return 模型名称集合
     */
    private Set<String> queryExistingModelNames(String tenantId, UUID providerId) {
        return definitionMapper.selectList(new LambdaQueryWrapper<ModelDefinitionEntity>()
                        .select(ModelDefinitionEntity::getModelName)
                        .eq(ModelDefinitionEntity::getTenantId, tenantId)
                        .eq(ModelDefinitionEntity::getProviderId, providerId))
                .stream()
                .map(ModelDefinitionEntity::getModelName)
                .collect(Collectors.toSet());
    }

    /**
     * 清除当前租户指定用途类型下的所有默认模型标记。
     *
     * @param tenantId  租户标识
     * @param modelType 模型用途类型编码
     */
    private void clearDefaultForType(String tenantId, String modelType) {
        definitionMapper.update(new LambdaUpdateWrapper<ModelDefinitionEntity>()
                .eq(ModelDefinitionEntity::getTenantId, tenantId)
                .eq(ModelDefinitionEntity::getModelType, modelType)
                .set(ModelDefinitionEntity::getDefaultModel, false));
    }

    /**
     * 校验供应商保存请求参数与服务地址安全性。
     *
     * @param cmd 模型供应商保存命令
     */
    private void validateProviderCommand(SaveProviderCommand cmd) {
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            // 供应商名称不能为空
            throw BusinessException.of(PlatformAdminErrorCode.PROVIDER_NAME_REQUIRED);
        }
        if (cmd.baseUrl() == null || cmd.baseUrl().isBlank()) {
            // 服务基础地址不能为空
            throw BusinessException.of(PlatformAdminErrorCode.PROVIDER_BASE_URL_REQUIRED);
        }
        UrlSafetyValidator.validateControlledEndpointUrl(cmd.baseUrl());
        ModelProviderProbeClient.normalizeHealthCheckPath(cmd.healthCheckPath());
    }

    /**
     * 查询当前租户下的指定供应商，不存在则抛出 404 异常。
     *
     * @param providerId 供应商主键 ID
     * @param tenantId   租户标识
     * @return 校验存在的模型供应商实体
     */
    private ModelProviderEntity requireProvider(UUID providerId, String tenantId) {
        ModelProviderEntity entity = providerMapper.selectOne(new LambdaQueryWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId));
        if (entity == null) {
            // 模型供应商不存在或无权操作
            throw BusinessException.of(PlatformAdminErrorCode.PROVIDER_NOT_FOUND_OR_FORBIDDEN);
        }
        return entity;
    }

    /**
     * 查询当前租户下的指定模型定义，不存在则抛出 404 异常。
     *
     * @param modelId  模型定义主键 ID
     * @param tenantId 租户标识
     * @return 校验存在的模型定义实体
     */
    private ModelDefinitionEntity requireModel(UUID modelId, String tenantId) {
        ModelDefinitionEntity entity = definitionMapper.selectOne(new LambdaQueryWrapper<ModelDefinitionEntity>()
                .eq(ModelDefinitionEntity::getId, modelId)
                .eq(ModelDefinitionEntity::getTenantId, tenantId));
        if (entity == null) {
            // 模型定义不存在或无权操作
            throw BusinessException.of(PlatformAdminErrorCode.MODEL_NOT_FOUND_OR_FORBIDDEN);
        }
        return entity;
    }

    /**
     * 获取当前已认证用户的租户标识，缺失登录上下文时按 Fail-Closed 策略拒绝。
     *
     * @return 当前用户的租户标识
     */
    private String requireTenantId() {
        return UserContextHolder.requireTenantId();
    }
}
