package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.security.UrlSafetyValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import cn.hutool.core.bean.copier.CopyOptions;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 模型供应商与模型定义管理服务。
 * <p>
 * 读写 PostgreSQL {@code platform_admin} Schema，提供 OpenAI 兼容与本地 Ollama 的配置维护、
 * Ollama 本地模型自动发现同步，以及面向运行期引擎的模型解析能力。
 */
@Service
public class ModelAdminServiceImpl implements ModelAdminService {

    private final ModelProviderMapper providerMapper;
    private final ModelDefinitionMapper definitionMapper;
    private final RestClient restClient;
    private final String secretMasterKey;

    /**
     * 构造模型管理业务服务实现类。
     *
     * @param providerMapper  模型供应商 Mapper
     * @param definitionMapper 模型定义 Mapper
     * @param secretMasterKey 凭据静态加密主密钥
     */
    public ModelAdminServiceImpl(
            ModelProviderMapper providerMapper,
            ModelDefinitionMapper definitionMapper,
            @Value("${cudx.security.secret-master-key:cudx-agent-platform-secret-key-2026-please-override-in-prod}")
            String secretMasterKey) {
        this.providerMapper = providerMapper;
        this.definitionMapper = definitionMapper;
        this.restClient = RestClient.create();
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
     *
     * @param name         供应商名称
     * @param providerType 协议类型（OPENAI_COMPATIBLE / OLLAMA）
     * @param baseUrl      服务基础地址
     * @param apiKey       访问密钥（Ollama 可为空）
     * @return 新建供应商 ID
     */
    @Override
    @DataChangeAudit("新增模型供应商")
    public UUID createProvider(String name, String providerType, String baseUrl, String apiKey) {
        String tenantId = requireTenantId();
        UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        ModelProviderEntity entity = new ModelProviderEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setName(name);
        entity.setProviderType(providerType);
        entity.setBaseUrl(baseUrl.trim());
        entity.setApiKey(SecretCryptoUtil.encrypt(apiKey, secretMasterKey));
        entity.setEnabled(true);
        entity.setHealthStatus("UNKNOWN");
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        providerMapper.insert(entity);
        return id;
    }

    /**
     * 删除当前租户下指定模型供应商，并在应用层事务内级联清理其名下的模型定义。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除模型供应商及关联模型", snapshot = true)
    public void deleteProvider(UUID providerId) {
        String tenantId = requireTenantId();
        ModelProviderEntity existing = providerMapper.selectOne(new LambdaQueryWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId));
        if (existing == null) {
            throw BusinessException.notFound("模型供应商不存在或无权操作");
        }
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
    public UUID createModel(CreateModelCommand cmd) {
        String tenantId = requireTenantId();
        ModelProviderEntity provider = providerMapper.selectOne(new LambdaQueryWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, cmd.providerId())
                .eq(ModelProviderEntity::getTenantId, tenantId));
        if (provider == null) {
            throw BusinessException.notFound("所属模型供应商不存在或不属于当前租户");
        }
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        if (cmd.isDefault()) {
            definitionMapper.update(null, new LambdaUpdateWrapper<ModelDefinitionEntity>()
                    .eq(ModelDefinitionEntity::getTenantId, tenantId)
                    .eq(ModelDefinitionEntity::getModelType, cmd.modelType())
                    .set(ModelDefinitionEntity::getDefaultModel, false));
        }
        ModelDefinitionEntity entity = new ModelDefinitionEntity();
        CudxBeanUtil.copyProperties(cmd, entity, CopyOptions.create().setIgnoreProperties("isDefault"));
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setContextWindow(32768);
        entity.setDefaultModel(cmd.isDefault());
        entity.setEnabled(true);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        definitionMapper.insert(entity);
        return id;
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
            throw BusinessException.notFound("模型定义不存在或无权操作");
        }
    }

    /**
     * 调用本地 Ollama {@code /api/tags} 接口，自动发现并同步当前租户未入库的本地模型。
     *
     * @param providerId Ollama 供应商 ID
     * @return 本次探测到的模型名称列表
     */
    @Override
    @SuppressWarnings("unchecked")
    public List<String> syncOllamaModels(UUID providerId) {
        String tenantId = requireTenantId();
        ModelProviderEntity provider = providerMapper.selectOne(new LambdaQueryWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId)
                .eq(ModelProviderEntity::getProviderType, ModelProviderType.OLLAMA.name()));
        if (provider == null || provider.getBaseUrl() == null || provider.getBaseUrl().isBlank()) {
            throw BusinessException.notFound("未找到当前租户下对应的本地模型供应商");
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
                    // 优先根据 Ollama 返回的 capabilities 识别用途与能力，避免将 Embedding 模型误标为 CHAT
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
                        createModel(new CreateModelCommand(
                                providerId, name, name + " (Ollama)", modelType,
                                supportsToolCalling, supportsThinking, false));
                    } else {
                        // 已存在时同步修正模型类型与能力标签（如将已误入库的 Embedding 模型纠正为 EMBEDDING）
                        definitionMapper.update(null, new LambdaUpdateWrapper<ModelDefinitionEntity>()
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
        // 同步成功后更新供应商健康状态
        providerMapper.update(null, new LambdaUpdateWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getTenantId, tenantId)
                .set(ModelProviderEntity::getHealthStatus, "UP")
                .set(ModelProviderEntity::getLastCheckedAt, OffsetDateTime.now())
                .set(ModelProviderEntity::getUpdatedAt, OffsetDateTime.now()));
        return synced;
    }

    /**
     * 根据模型名称与 Ollama 能力列表推断模型用途类型（CHAT / EMBEDDING / RERANK）。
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
     * 按租户解析运行期模型完整配置（仅供 cudx-agent-runtime 内部调用，自动解密 API Key）。
     *
     * @param modelDefinitionId 指定模型 ID；为空时自动返回该租户默认启用的 CHAT 模型
     * @param tenantId          租户标识
     * @return 运行期模型配置
     */
    @Override
    public ModelRuntimeConfig resolveRuntimeConfig(UUID modelDefinitionId, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.badRequest("租户标识不能为空");
        }
        String normalizedTenant = tenantId.trim();
        List<Map<String, Object>> rows = modelDefinitionId != null
                ? definitionMapper.selectRuntimeConfigById(normalizedTenant, modelDefinitionId)
                : definitionMapper.selectDefaultChatRuntimeConfig(normalizedTenant);
        if (rows == null || rows.isEmpty()) {
            throw new IllegalStateException("No enabled chat model found for tenant: " + normalizedTenant);
        }
        return toRuntimeConfig(rows.getFirst());
    }

    /**
     * 获取当前已认证用户的租户标识，缺失登录上下文时按 Fail-Closed 策略拒绝。
     *
     * @return 当前租户标识
     */
    private String requireTenantId() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated() || ctx.tenantId() == null || ctx.tenantId().isBlank()) {
            throw BusinessException.unauthorized("未登录或缺少租户上下文");
        }
        return ctx.tenantId().trim();
    }

    /**
     * 将数据库查询行映射为运行期模型配置对象（透明解密存储的 API Key）。
     *
     * @param row 数据库查询行
     * @return 运行期模型配置
     */
    private ModelRuntimeConfig toRuntimeConfig(Map<String, Object> row) {
        UUID id = toUuid(row.get("id"));
        UUID providerId = toUuid(row.get("provider_id"));
        int contextWindow = row.get("context_window") instanceof Number n ? n.intValue() : 32768;
        String storedApiKey = row.get("api_key") != null ? String.valueOf(row.get("api_key")) : null;
        String plainApiKey = SecretCryptoUtil.decrypt(storedApiKey, secretMasterKey);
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
                Map.of()
        );
    }

    /**
     * 将数据库对象安全转换为 {@link UUID}。
     *
     * @param value 数据库列值
     * @return UUID 实例或 {@code null}
     */
    private UUID toUuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID u ? u : UUID.fromString(value.toString());
    }
}
