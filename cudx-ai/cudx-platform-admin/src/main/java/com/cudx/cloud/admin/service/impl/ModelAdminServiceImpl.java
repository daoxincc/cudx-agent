package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.enums.ProviderHealthStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.SafeRestClientFactory;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.security.UrlSafetyValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 模型供应商与模型定义管理服务。
 * <p>
 * 读写 PostgreSQL {@code platform_admin} Schema，提供 OpenAI 兼容与本地 Ollama 的全生命周期配置维护、
 * 连通性探活、本地模型自动发现同步，以及面向运行期引擎与检索服务的动态模型解析能力。
 */
@Service
public class ModelAdminServiceImpl implements ModelAdminService {

    private static final Logger log = LoggerFactory.getLogger(ModelAdminServiceImpl.class);
    private static final int DEFAULT_TIMEOUT_MS = 30000;
    private static final int DEFAULT_MAX_RETRIES = 2;
    private static final int DEFAULT_CONTEXT_WINDOW = 32768;

    private final ModelProviderMapper providerMapper;
    private final ModelDefinitionMapper definitionMapper;
    private final RestClient restClient;
    private final String secretMasterKey;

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
        this.restClient = SafeRestClientFactory.create(false);
        this.secretMasterKey = secretMasterKey;
    }

    /**
     * 按当前租户查询所有模型供应商列表（API Key 已脱敏）。
     */
    @Override
    public List<Map<String, Object>> listProviders() {
        return providerMapper.selectMaskedProviders(requireTenantId());
    }

    /**
     * 新增模型供应商配置（API Key 经 AES-256-GCM 静态加密后落盘，并对服务地址执行安全校验）。
     */
    @Override
    @DataChangeAudit("新增模型供应商")
    public UUID createProvider(SaveProviderCommand cmd) {
        String tenantId = requireTenantId();
        validateProviderCommand(cmd);
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        ModelProviderEntity entity = new ModelProviderEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setName(cmd.name().trim());
        entity.setProviderType(ModelProviderType.parseOrDefault(cmd.providerType()).name());
        entity.setBaseUrl(cmd.baseUrl().trim());
        entity.setHealthCheckPath(normalizeHealthCheckPath(cmd.healthCheckPath()));
        entity.setApiKey(SecretCryptoUtil.encrypt(cmd.apiKey(), secretMasterKey));
        entity.setTimeoutMs(normalizePositive(cmd.timeoutMs(), DEFAULT_TIMEOUT_MS));
        entity.setMaxRetries(normalizeNonNegative(cmd.maxRetries(), DEFAULT_MAX_RETRIES));
        entity.setEnabled(true);
        entity.setHealthStatus(ProviderHealthStatus.UNKNOWN.name());
        providerMapper.insert(entity);
        return id;
    }

    /**
     * 更新当前租户下指定模型供应商配置；若未传入新 API Key 则保留原有加密凭据。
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
        existing.setHealthCheckPath(normalizeHealthCheckPath(cmd.healthCheckPath()));
        if (cmd.apiKey() != null && !cmd.apiKey().isBlank()) {
            existing.setApiKey(SecretCryptoUtil.encrypt(cmd.apiKey().trim(), secretMasterKey));
        }
        existing.setTimeoutMs(normalizePositive(cmd.timeoutMs(), DEFAULT_TIMEOUT_MS));
        existing.setMaxRetries(normalizeNonNegative(cmd.maxRetries(), DEFAULT_MAX_RETRIES));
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
     */
    @Override
    public ProviderHealthResult testProviderConnection(UUID providerId) {
        String tenantId = requireTenantId();
        ModelProviderEntity provider = requireProvider(providerId, tenantId);
        String baseUrl = provider.getBaseUrl().trim();
        UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String probeUrl = resolveProbeUrl(normalized, provider.getProviderType(), provider.getHealthCheckPath());
        String plainApiKey = SecretCryptoUtil.decrypt(provider.getApiKey(), secretMasterKey);

        long start = System.currentTimeMillis();
        boolean reachable = false;
        String message;
        try {
            RestClient.RequestHeadersSpec<?> req = restClient.get().uri(probeUrl);
            if (plainApiKey != null && !plainApiKey.isBlank()) {
                req = req.header(HttpHeaders.AUTHORIZATION, "Bearer " + plainApiKey);
            }
            req.retrieve().toBodilessEntity();
            reachable = true;
            message = "连接正常";
        } catch (Exception ex) {
            log.warn("模型供应商连通性探活失败: providerId={}, url={}, reason={}", providerId, probeUrl, ex.getMessage());
            message = "连接失败: " + ex.getMessage();
        }
        long latencyMs = System.currentTimeMillis() - start;
        String healthStatus = reachable ? ProviderHealthStatus.UP.name() : ProviderHealthStatus.DOWN.name();
        OffsetDateTime now = OffsetDateTime.now();
        providerMapper.update(new LambdaUpdateWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId)
                .set(ModelProviderEntity::getHealthStatus, healthStatus)
                .set(ModelProviderEntity::getLastCheckedAt, now)
                .set(ModelProviderEntity::getUpdatedAt, now));
        return new ProviderHealthResult(reachable, healthStatus, latencyMs, message);
    }

    /**
     * 删除当前租户下指定模型供应商，并在应用层事务内级联清理其名下的模型定义。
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
     */
    @Override
    public List<Map<String, Object>> listModels() {
        return definitionMapper.selectModelsWithProvider(requireTenantId());
    }

    /**
     * 新增模型定义；若设为默认模型，会自动取消当前租户同用途下的其他默认标记。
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
        existing.setContextWindow(normalizePositive(cmd.contextWindow(), DEFAULT_CONTEXT_WINDOW));
        Integer maxOutputTokens = normalizeOptionalPositive(cmd.maxOutputTokens());
        existing.setMaxOutputTokens(maxOutputTokens);
        existing.setInputPricePer1k(normalizePrice(cmd.inputPricePer1k()));
        existing.setOutputPricePer1k(normalizePrice(cmd.outputPricePer1k()));
        existing.setCachedPricePer1k(normalizePrice(cmd.cachedPricePer1k()));
        existing.setCurrency(normalizeCurrency(cmd.currency()));
        existing.setRateLimitRpm(normalizeNonNegative(cmd.rateLimitRpm(), 0));
        existing.setRateLimitTpm(normalizeNonNegative(cmd.rateLimitTpm(), 0));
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
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("同步本地模型列表")
    @SuppressWarnings("unchecked")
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
        String baseUrl = provider.getBaseUrl().trim();
        UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        Map<String, Object> response = restClient.get()
                .uri(normalized + "/api/tags")
                .retrieve()
                .body(Map.class);
        List<String> synced = new ArrayList<>();
        if (response != null && response.get("models") instanceof List<?> models) {
            for (Object item : models) {
                if (item instanceof Map<?, ?> m && m.get("name") instanceof String name) {
                    List<String> capabilities = m.get("capabilities") instanceof List<?> caps
                            ? caps.stream().map(String::valueOf).map(String::toLowerCase).toList()
                            : List.of();
                    String lowerName = name.toLowerCase();
                    String modelType = detectModelType(lowerName, capabilities);
                    boolean supportsToolCalling = ModelType.CHAT.name().equals(modelType)
                            && (capabilities.isEmpty() || capabilities.contains("tools"));
                    boolean supportsThinking = capabilities.contains("thinking");

                    Long count = definitionMapper.selectCount(new LambdaQueryWrapper<ModelDefinitionEntity>()
                            .eq(ModelDefinitionEntity::getTenantId, tenantId)
                            .eq(ModelDefinitionEntity::getProviderId, providerId)
                            .eq(ModelDefinitionEntity::getModelName, name));
                    if (count == null || count == 0) {
                        insertModelEntity(tenantId, new SaveModelCommand(
                                providerId, name, name + " (Ollama)", modelType,
                                supportsToolCalling, supportsThinking, DEFAULT_CONTEXT_WINDOW,
                                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "CNY", 0, 0, false));
                    } else {
                        definitionMapper.update(new LambdaUpdateWrapper<ModelDefinitionEntity>()
                                .eq(ModelDefinitionEntity::getTenantId, tenantId)
                                .eq(ModelDefinitionEntity::getProviderId, providerId)
                                .eq(ModelDefinitionEntity::getModelName, name)
                                .set(ModelDefinitionEntity::getModelType, modelType)
                                .set(ModelDefinitionEntity::getSupportsToolCalling, supportsToolCalling)
                                .set(ModelDefinitionEntity::getSupportsThinking, supportsThinking)
                                .set(ModelDefinitionEntity::getUpdatedAt, OffsetDateTime.now()));
                    }
                    synced.add(name);
                }
            }
        }
        providerMapper.update(new LambdaUpdateWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId)
                .set(ModelProviderEntity::getHealthStatus, ProviderHealthStatus.UP.name())
                .set(ModelProviderEntity::getLastCheckedAt, OffsetDateTime.now())
                .set(ModelProviderEntity::getUpdatedAt, OffsetDateTime.now()));
        return synced;
    }

    /**
     * 拉取指定供应商远程可用的模型列表（同时支持 OpenAI 兼容协议与 Ollama），
     * 并结合当前租户已入库模型标记 {@code imported} 状态，供前端弹窗搜索勾选导入。
     */
    @Override
    @SuppressWarnings("unchecked")
    public List<RemoteModelItem> fetchRemoteModels(UUID providerId) {
        String tenantId = requireTenantId();
        ModelProviderEntity provider = requireProvider(providerId, tenantId);
        if (provider.getBaseUrl() == null || provider.getBaseUrl().isBlank()) {
            // 模型供应商未配置服务地址
            throw BusinessException.of(PlatformAdminErrorCode.PROVIDER_BASE_URL_MISSING);
        }
        String baseUrl = provider.getBaseUrl().trim();
        UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String endpointUrl = resolveModelsUrl(normalized, provider.getProviderType());
        String plainApiKey = SecretCryptoUtil.decrypt(provider.getApiKey(), secretMasterKey);

        Map<String, Object> response;
        try {
            RestClient.RequestHeadersSpec<?> req = restClient.get().uri(endpointUrl);
            if (plainApiKey != null && !plainApiKey.isBlank()) {
                req = req.header(HttpHeaders.AUTHORIZATION, "Bearer " + plainApiKey);
            }
            response = req.retrieve().body(Map.class);
        } catch (Exception ex) {
            log.warn("拉取模型供应商远程模型列表失败: providerId={}, url={}, reason={}",
                    providerId, endpointUrl, ex.getMessage());
            // 拉取远程模型列表失败：{0}
            throw BusinessException.of(PlatformAdminErrorCode.REMOTE_MODEL_LIST_FETCH_FAILED, ex.getMessage());
        }

        Set<String> existingNames = definitionMapper.selectList(new LambdaQueryWrapper<ModelDefinitionEntity>()
                        .select(ModelDefinitionEntity::getModelName)
                        .eq(ModelDefinitionEntity::getTenantId, tenantId)
                        .eq(ModelDefinitionEntity::getProviderId, providerId))
                .stream()
                .map(ModelDefinitionEntity::getModelName)
                .collect(Collectors.toSet());

        Map<String, RemoteModelItem> deduped = parseRemoteModels(provider.getProviderType(), response, existingNames);

        providerMapper.update(new LambdaUpdateWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId)
                .set(ModelProviderEntity::getHealthStatus, ProviderHealthStatus.UP.name())
                .set(ModelProviderEntity::getLastCheckedAt, OffsetDateTime.now())
                .set(ModelProviderEntity::getUpdatedAt, OffsetDateTime.now()));

        return deduped.values().stream()
                .sorted(Comparator.comparing(RemoteModelItem::imported)
                        .thenComparing(RemoteModelItem::modelName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /**
     * 批量导入用户勾选的模型定义（幂等：当前供应商下已存在同名模型时自动跳过）。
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
        Set<String> existingNames = definitionMapper.selectList(new LambdaQueryWrapper<ModelDefinitionEntity>()
                        .select(ModelDefinitionEntity::getModelName)
                        .eq(ModelDefinitionEntity::getTenantId, tenantId)
                        .eq(ModelDefinitionEntity::getProviderId, providerId))
                .stream()
                .map(ModelDefinitionEntity::getModelName)
                .collect(Collectors.toSet());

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
                    DEFAULT_CONTEXT_WINDOW,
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
        return toRuntimeConfig(rows.getFirst());
    }

    /**
     * 按租户与模型用途类型解析默认启用的运行期模型配置（CHAT / EMBEDDING / RERANK）。
     */
    @Override
    public ModelRuntimeConfig resolveDefaultRuntimeConfigByType(ModelType modelType, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 租户标识不能为空
            throw BusinessException.of(PlatformAdminErrorCode.TENANT_ID_REQUIRED);
        }
        ModelType targetType = modelType != null ? modelType : ModelType.CHAT;
        String normalizedTenant = tenantId.trim();
        List<Map<String, Object>> rows = definitionMapper.selectDefaultRuntimeConfigByType(normalizedTenant, targetType.name());
        if (rows == null || rows.isEmpty()) {
            // 未找到当前租户下已启用的 {0} 模型
            throw BusinessException.of(PlatformAdminErrorCode.ENABLED_MODEL_NOT_FOUND_BY_TYPE, targetType.name());
        }
        return toRuntimeConfig(rows.getFirst());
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
        OffsetDateTime now = OffsetDateTime.now();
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
        entity.setContextWindow(normalizePositive(cmd.contextWindow(), DEFAULT_CONTEXT_WINDOW));
        entity.setMaxOutputTokens(normalizeOptionalPositive(cmd.maxOutputTokens()));
        entity.setInputPricePer1k(normalizePrice(cmd.inputPricePer1k()));
        entity.setOutputPricePer1k(normalizePrice(cmd.outputPricePer1k()));
        entity.setCachedPricePer1k(normalizePrice(cmd.cachedPricePer1k()));
        entity.setCurrency(normalizeCurrency(cmd.currency()));
        entity.setRateLimitRpm(normalizeNonNegative(cmd.rateLimitRpm(), 0));
        entity.setRateLimitTpm(normalizeNonNegative(cmd.rateLimitTpm(), 0));
        entity.setDefaultModel(cmd.isDefault());
        entity.setEnabled(true);
        entity.setConfigRevision(1);
        definitionMapper.insert(entity);
        return id;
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
        normalizeHealthCheckPath(cmd.healthCheckPath());
    }

    /**
     * 规范化并校验可选自定义健康检查相对路径（防路径穿越与绝对 URL 注入）。
     *
     * @param rawPath 原始健康检查路径
     * @return 规范化后的相对路径，未配置时返回 {@code null}
     */
    private String normalizeHealthCheckPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        String trimmed = rawPath.trim();
        if (trimmed.contains("://") || trimmed.startsWith("//") || trimmed.contains("..")
                || trimmed.contains(" ") || trimmed.contains("\r") || trimmed.contains("\n")) {
            // 自定义探活路径必须为合法相对路径，例如 /health 或 /v1/models
            throw BusinessException.of(PlatformAdminErrorCode.PROVIDER_HEALTH_PATH_INVALID);
        }
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    /**
     * 根据供应商协议类型与可选自定义探活路径构造轻量探活地址。
     *
     * @param normalizedBaseUrl 去除末尾斜杠的基础地址
     * @param providerType      供应商协议类型
     * @param customHealthPath  可选自定义健康检查路径
     * @return 完整探活请求 URL
     */
    private String resolveProbeUrl(String normalizedBaseUrl, String providerType, String customHealthPath) {
        String normalizedCustom = normalizeHealthCheckPath(customHealthPath);
        if (normalizedCustom != null) {
            String root = ModelProviderType.TEI.name().equalsIgnoreCase(providerType)
                    ? stripTeiEndpointSuffix(normalizedBaseUrl)
                    : normalizedBaseUrl;
            return root + normalizedCustom;
        }
        if (ModelProviderType.TEI.name().equalsIgnoreCase(providerType)) {
            return stripTeiEndpointSuffix(normalizedBaseUrl) + "/health";
        }
        if (ModelProviderType.OLLAMA.name().equalsIgnoreCase(providerType)) {
            return normalizedBaseUrl + "/api/tags";
        }
        if (normalizedBaseUrl.endsWith("/v1")) {
            return normalizedBaseUrl + "/models";
        }
        return normalizedBaseUrl + "/v1/models";
    }

    /**
     * 根据供应商协议类型构造远程模型清单查询地址。
     *
     * @param normalizedBaseUrl 去除末尾斜杠的基础地址
     * @param providerType      供应商协议类型
     * @return 远程模型清单查询 URL
     */
    private String resolveModelsUrl(String normalizedBaseUrl, String providerType) {
        if (ModelProviderType.TEI.name().equalsIgnoreCase(providerType)) {
            return stripTeiEndpointSuffix(normalizedBaseUrl) + "/info";
        }
        return resolveProbeUrl(normalizedBaseUrl, providerType, null);
    }

    /**
     * 去除 TEI 服务基础地址尾部冗余的 {@code /rerank}、{@code /v1/rerank} 或 {@code /embed} 路径，
     * 便于拼接 {@code /health} 与 {@code /info}。
     *
     * @param normalizedBaseUrl 去除末尾斜杠的基础地址
     * @return 去除端点后缀后的服务根地址
     */
    private String stripTeiEndpointSuffix(String normalizedBaseUrl) {
        for (String suffix : List.of("/v1/rerank", "/rerank", "/embed")) {
            if (normalizedBaseUrl.endsWith(suffix)) {
                return normalizedBaseUrl.substring(0, normalizedBaseUrl.length() - suffix.length());
            }
        }
        return normalizedBaseUrl;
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
     * 解析远程供应商返回的模型清单，兼容 OpenAI {@code data[]}、Ollama {@code models[]} 与 TEI {@code /info} 结构。
     *
     * @param providerType  供应商协议类型
     * @param response      远程接口返回的 JSON 映射
     * @param existingNames 当前供应商下已入库的模型名称集合
     * @return 按模型名称去重后的远程模型项映射
     */
    private Map<String, RemoteModelItem> parseRemoteModels(
            String providerType,
            Map<String, Object> response,
            Set<String> existingNames
    ) {
        Map<String, RemoteModelItem> result = new LinkedHashMap<>();
        if (response == null) {
            return result;
        }
        if (ModelProviderType.TEI.name().equalsIgnoreCase(providerType)) {
            Object rawModelId = response.get("model_id") != null ? response.get("model_id") : response.get("id");
            if (rawModelId instanceof String idStr && !idStr.isBlank()) {
                String modelName = idStr.trim();
                String modelType = resolveTeiModelType(response, modelName);
                result.putIfAbsent(modelName, new RemoteModelItem(
                        modelName, modelName, modelType, false, false,
                        "tei", existingNames.contains(modelName)));
            }
            return result;
        }
        boolean isOllama = ModelProviderType.OLLAMA.name().equalsIgnoreCase(providerType);
        if (isOllama && response.get("models") instanceof List<?> models) {
            for (Object item : models) {
                if (item instanceof Map<?, ?> m && m.get("name") instanceof String rawName && !rawName.isBlank()) {
                    String name = rawName.trim();
                    List<String> capabilities = m.get("capabilities") instanceof List<?> caps
                            ? caps.stream().map(String::valueOf).map(String::toLowerCase).toList()
                            : List.of();
                    String lowerName = name.toLowerCase();
                    String modelType = detectModelType(lowerName, capabilities);
                    boolean supportsToolCalling = ModelType.CHAT.name().equals(modelType)
                            && (capabilities.isEmpty() || capabilities.contains("tools"));
                    boolean supportsThinking = capabilities.contains("thinking") || detectThinkingSupport(lowerName);
                    result.putIfAbsent(name, new RemoteModelItem(
                            name, name, modelType, supportsToolCalling, supportsThinking,
                            "ollama", existingNames.contains(name)));
                }
            }
            return result;
        }

        Object rawList = response.get("data") instanceof List<?> ? response.get("data") : response.get("models");
        if (rawList instanceof List<?> items) {
            for (Object item : items) {
                if (item instanceof Map<?, ?> m) {
                    Object rawId = m.get("id") != null ? m.get("id") : m.get("name");
                    if (rawId instanceof String idStr && !idStr.isBlank()) {
                        String modelName = idStr.trim();
                        String lowerName = modelName.toLowerCase();
                        String modelType = detectModelType(lowerName, List.of());
                        boolean supportsToolCalling = ModelType.CHAT.name().equals(modelType);
                        boolean supportsThinking = ModelType.CHAT.name().equals(modelType)
                                && detectThinkingSupport(lowerName);
                        String ownedBy = m.get("owned_by") != null ? String.valueOf(m.get("owned_by")) : null;
                        result.putIfAbsent(modelName, new RemoteModelItem(
                                modelName, modelName, modelType, supportsToolCalling, supportsThinking,
                                ownedBy, existingNames.contains(modelName)));
                    }
                }
            }
        }
        return result;
    }

    /**
     * 根据模型名称启发式判断是否支持深度思考推理模式。
     *
     * @param lowerName 小写规范化后的模型名称
     * @return 支持深度思考返回 {@code true}
     */
    private boolean detectThinkingSupport(String lowerName) {
        return lowerName.contains("reasoner")
                || lowerName.contains("thinking")
                || lowerName.contains("qwq")
                || lowerName.contains("deepseek-r1")
                || lowerName.startsWith("o1")
                || lowerName.startsWith("o3")
                || lowerName.startsWith("o4");
    }

    /**
     * 从 TEI 服务的 {@code /info} 元信息中识别模型用途类型（支持 {@code EMBEDDING} 与 {@code RERANK}）。
     *
     * @param info      TEI {@code /info} 响应体映射
     * @param modelName 模型名称
     * @return 识别出的模型用途类型编码
     */
    private String resolveTeiModelType(Map<String, Object> info, String modelName) {
        if (info.get("model_type") instanceof Map<?, ?> typeMap) {
            if (typeMap.containsKey("reranker") || typeMap.containsKey("classifier")) {
                return ModelType.RERANK.name();
            }
            if (typeMap.containsKey("embedding")) {
                return ModelType.EMBEDDING.name();
            }
        }
        String lowerName = modelName.toLowerCase();
        if (lowerName.contains("embed") && !lowerName.contains("rerank")) {
            return ModelType.EMBEDDING.name();
        }
        return ModelType.RERANK.name();
    }

    /**
     * 根据模型名称与 Ollama 能力列表推断模型用途类型（CHAT / EMBEDDING / RERANK）。
     *
     * @param lowerName    小写规范化后的模型名称
     * @param capabilities 模型声明的能力标识列表
     * @return 推断出的模型用途类型编码
     */
    private String detectModelType(String lowerName, List<String> capabilities) {
        if ((capabilities.contains("embedding") && !capabilities.contains("completion"))
                || lowerName.contains("embed") || lowerName.contains("bge-m3")) {
            return ModelType.EMBEDDING.name();
        }
        if (lowerName.contains("rerank")) {
            return ModelType.RERANK.name();
        }
        return ModelType.CHAT.name();
    }

    /**
     * 获取当前已认证用户的租户标识，缺失登录上下文时按 Fail-Closed 策略拒绝。
     *
     * @return 当前用户的租户标识
     */
    private String requireTenantId() {
        return UserContextHolder.requireTenantId();
    }

    /**
     * 将数据库查询行映射为运行期模型配置对象（透明解密存储的 API Key，并在扩展参数中携带单价与超时）。
     *
     * @param row 模型与供应商关联查询结果行
     * @return 运行期完整模型配置
     */
    private ModelRuntimeConfig toRuntimeConfig(Map<String, Object> row) {
        UUID id = toUuid(row.get("id"));
        UUID providerId = toUuid(row.get("provider_id"));
        int contextWindow = row.get("context_window") instanceof Number n ? n.intValue() : DEFAULT_CONTEXT_WINDOW;
        Integer maxOutputTokens = row.get("max_output_tokens") instanceof Number m && m.intValue() > 0
                ? m.intValue() : null;
        String storedApiKey = row.get("api_key") != null ? String.valueOf(row.get("api_key")) : null;
        String plainApiKey = SecretCryptoUtil.decrypt(storedApiKey, secretMasterKey);
        Map<String, Object> extra = new HashMap<>();
        if (row.get("input_price_per_1k") != null) {
            extra.put("inputPricePer1k", row.get("input_price_per_1k"));
        }
        if (row.get("output_price_per_1k") != null) {
            extra.put("outputPricePer1k", row.get("output_price_per_1k"));
        }
        if (row.get("cached_price_per_1k") != null) {
            extra.put("cachedPricePer1k", row.get("cached_price_per_1k"));
        }
        if (row.get("currency") != null) {
            extra.put("currency", String.valueOf(row.get("currency")));
        }
        if (row.get("timeout_ms") != null) {
            extra.put("timeoutMs", row.get("timeout_ms"));
        }
        if (row.get("max_retries") != null) {
            extra.put("maxRetries", row.get("max_retries"));
        }
        return new ModelRuntimeConfig(
                id,
                providerId,
                row.get("provider_name") != null ? String.valueOf(row.get("provider_name")) : null,
                ModelProviderType.parseOrDefault(row.get("provider_type") != null ? String.valueOf(row.get("provider_type")) : null),
                row.get("base_url") != null ? String.valueOf(row.get("base_url")) : null,
                plainApiKey,
                row.get("model_name") != null ? String.valueOf(row.get("model_name")) : null,
                row.get("display_name") != null ? String.valueOf(row.get("display_name")) : null,
                ModelType.parseOrDefault(row.get("model_type") != null ? String.valueOf(row.get("model_type")) : null),
                Boolean.TRUE.equals(row.get("supports_tool_calling")),
                Boolean.TRUE.equals(row.get("supports_thinking")),
                contextWindow,
                extra,
                maxOutputTokens
        );
    }

    /**
     * 规范化可选正整数配置（空或非正数统一置为 null，表示沿用调用场景默认值）。
     *
     * @param val 原始整数配置值
     * @return 正整数或 {@code null}
     */
    private Integer normalizeOptionalPositive(Integer val) {
        return (val != null && val > 0) ? val : null;
    }

    /**
     * 规范化正整数配置。
     *
     * @param val      原始整数配置值
     * @param fallback 无效时的默认正整数值
     * @return 规范化后的正整数
     */
    private int normalizePositive(Integer val, int fallback) {
        return (val != null && val > 0) ? val : fallback;
    }

    /**
     * 规范化非负整数配置。
     *
     * @param val      原始整数配置值
     * @param fallback 无效时的默认非负整数值
     * @return 规范化后的非负整数
     */
    private int normalizeNonNegative(Integer val, int fallback) {
        return (val != null && val >= 0) ? val : fallback;
    }

    /**
     * 规范化非负单价。
     *
     * @param val 原始单价数值
     * @return 非负高精度单价，为空或为负时返回 {@link BigDecimal#ZERO}
     */
    private BigDecimal normalizePrice(BigDecimal val) {
        return (val != null && val.compareTo(BigDecimal.ZERO) >= 0) ? val : BigDecimal.ZERO;
    }

    /**
     * 规范化币种编码。
     *
     * @param currency 原始币种编码
     * @return 大写规范化后的币种编码，为空时默认返回 {@code CNY}
     */
    private String normalizeCurrency(String currency) {
        return (currency == null || currency.isBlank()) ? "CNY" : currency.trim().toUpperCase();
    }

    /**
     * 将数据库对象安全转换为 {@link UUID}。
     *
     * @param value 数据库原始字段值
     * @return 转换后的 UUID，输入为空时返回 {@code null}
     */
    private UUID toUuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID u ? u : UUID.fromString(value.toString());
    }
}
