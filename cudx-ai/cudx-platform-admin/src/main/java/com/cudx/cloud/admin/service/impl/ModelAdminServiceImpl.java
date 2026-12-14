package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import cn.hutool.core.bean.copier.CopyOptions;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.enums.ModelProviderType;
import com.cudx.cloud.admin.enums.ModelType;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.common.audit.AuditReporter;
import com.cudx.cloud.common.dto.ModelRuntimeConfig;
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
    private final AuditReporter auditReporter;
    private final RestClient restClient;

    /**
     * 构造模型管理业务服务实现类。
     *
     * @param providerMapper   模型供应商 Mapper
     * @param definitionMapper 模型定义 Mapper
     * @param auditReporter    审计上报组件
     */
    public ModelAdminServiceImpl(ModelProviderMapper providerMapper,
                                 ModelDefinitionMapper definitionMapper,
                                 AuditReporter auditReporter) {
        this.providerMapper = providerMapper;
        this.definitionMapper = definitionMapper;
        this.auditReporter = auditReporter;
        this.restClient = RestClient.create();
    }

    /**
     * 查询所有模型供应商列表（API Key 已脱敏）。
     */
    @Override
    public List<Map<String, Object>> listProviders() {
        return providerMapper.selectMaskedProviders();
    }

    /**
     * 新增模型供应商配置。
     *
     * @param name         供应商名称
     * @param providerType 协议类型（OPENAI_COMPATIBLE / OLLAMA）
     * @param baseUrl      服务基础地址
     * @param apiKey       访问密钥（Ollama 可为空）
     * @return 新建供应商 ID
     */
    public UUID createProvider(String name, String providerType, String baseUrl, String apiKey) {
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        ModelProviderEntity entity = new ModelProviderEntity();
        entity.setId(id);
        entity.setTenantId("default");
        entity.setName(name);
        entity.setProviderType(providerType);
        entity.setBaseUrl(baseUrl);
        entity.setApiKey(apiKey);
        entity.setEnabled(true);
        entity.setHealthStatus("UNKNOWN");
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        providerMapper.insert(entity);
        auditReporter.recordDataChange(new AuditReporter.DataChangeCommand(
                "platform", "model_provider", id.toString(),
                "CREATE", null, toProviderSnapshot(entity), "新增模型供应商", null));
        return id;
    }

    /**
     * 删除指定模型供应商，并在应用层事务内级联清理其名下的模型定义。
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteProvider(UUID providerId) {
        ModelProviderEntity existing = providerMapper.selectById(providerId);
        definitionMapper.delete(new LambdaQueryWrapper<ModelDefinitionEntity>()
                .eq(ModelDefinitionEntity::getProviderId, providerId));
        providerMapper.deleteById(providerId);
        if (existing != null) {
            auditReporter.recordDataChange(new AuditReporter.DataChangeCommand(
                    "platform", "model_provider", providerId.toString(),
                    "DELETE", toProviderSnapshot(existing), null, "删除模型供应商及关联模型", null));
        }
    }

    /**
     * 查询所有已配置的模型定义（按默认模型优先排序）。
     */
    @Override
    public List<Map<String, Object>> listModels() {
        return definitionMapper.selectModelsWithProvider();
    }

    /**
     * 新增模型定义；若设为默认模型，会自动取消同用途下的其他默认标记。
     */
    @Override
    public UUID createModel(CreateModelCommand cmd) {
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        if (cmd.isDefault()) {
            definitionMapper.update(null, new LambdaUpdateWrapper<ModelDefinitionEntity>()
                    .eq(ModelDefinitionEntity::getModelType, cmd.modelType())
                    .set(ModelDefinitionEntity::getDefaultModel, false));
        }
        ModelDefinitionEntity entity = new ModelDefinitionEntity();
        CudxBeanUtil.copyProperties(cmd, entity, CopyOptions.create().setIgnoreProperties("isDefault"));
        entity.setId(id);
        entity.setTenantId("default");
        entity.setContextWindow(32768);
        entity.setDefaultModel(cmd.isDefault());
        entity.setEnabled(true);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        definitionMapper.insert(entity);
        auditReporter.recordDataChange(new AuditReporter.DataChangeCommand(
                "platform", "model_definition", id.toString(),
                "CREATE", null, toModelSnapshot(entity), "新增模型配置", null));
        return id;
    }

    /**
     * 删除指定模型定义。
     */
    public void deleteModel(UUID modelId) {
        ModelDefinitionEntity existing = definitionMapper.selectById(modelId);
        definitionMapper.deleteById(modelId);
        if (existing != null) {
            auditReporter.recordDataChange(new AuditReporter.DataChangeCommand(
                    "platform", "model_definition", modelId.toString(),
                    "DELETE", toModelSnapshot(existing), null, "删除模型配置", null));
        }
    }

    /**
     * 将模型供应商实体转换为审计快照 Map。
     *
     * @param e 模型供应商实体
     * @return 供应商关键字段快照
     */
    private Map<String, Object> toProviderSnapshot(ModelProviderEntity e) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("name", e.getName());
        map.put("providerType", e.getProviderType());
        map.put("baseUrl", e.getBaseUrl());
        map.put("apiKey", e.getApiKey());
        map.put("enabled", e.getEnabled());
        return map;
    }

    /**
     * 将模型定义实体转换为审计快照 Map。
     *
     * @param e 模型定义实体
     * @return 模型定义关键字段快照
     */
    private Map<String, Object> toModelSnapshot(ModelDefinitionEntity e) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("providerId", e.getProviderId() != null ? e.getProviderId().toString() : null);
        map.put("modelName", e.getModelName());
        map.put("displayName", e.getDisplayName());
        map.put("modelType", e.getModelType());
        map.put("supportsToolCalling", e.getSupportsToolCalling());
        map.put("supportsThinking", e.getSupportsThinking());
        map.put("isDefault", e.getDefaultModel());
        map.put("enabled", e.getEnabled());
        return map;
    }

    /**
     * 调用本地 Ollama {@code /api/tags} 接口，自动发现并同步未入库的本地模型。
     *
     * @param providerId Ollama 供应商 ID
     * @return 本次探测到的模型名称列表
     */
    @Override
    @SuppressWarnings("unchecked")
    public List<String> syncOllamaModels(UUID providerId) {
        ModelProviderEntity provider = providerMapper.selectOne(new LambdaQueryWrapper<ModelProviderEntity>()
                .eq(ModelProviderEntity::getId, providerId)
                .eq(ModelProviderEntity::getProviderType, ModelProviderType.OLLAMA.name()));
        if (provider == null || provider.getBaseUrl() == null || provider.getBaseUrl().isBlank()) {
            throw new IllegalArgumentException("Ollama provider not found: " + providerId);
        }
        String baseUrl = provider.getBaseUrl();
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
                            .eq(ModelDefinitionEntity::getProviderId, providerId)
                            .eq(ModelDefinitionEntity::getModelName, name));
                    if (count == null || count == 0) {
                        createModel(new CreateModelCommand(
                                providerId, name, name + " (Ollama)", modelType,
                                supportsToolCalling, supportsThinking, false));
                    } else {
                        // 已存在时同步修正模型类型与能力标签（如将已误入库的 Embedding 模型纠正为 EMBEDDING）
                        definitionMapper.update(null, new LambdaUpdateWrapper<ModelDefinitionEntity>()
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
     * 解析运行期模型完整配置（供 cudx-agent-runtime 内部调用）。
     *
     * @param modelDefinitionId 指定模型 ID；为空时自动返回默认启用的 CHAT 模型
     * @return 运行期模型配置
     */
    @Override
    public ModelRuntimeConfig resolveRuntimeConfig(UUID modelDefinitionId) {
        List<Map<String, Object>> rows = modelDefinitionId != null
                ? definitionMapper.selectRuntimeConfigById(modelDefinitionId)
                : definitionMapper.selectDefaultChatRuntimeConfig();
        if (rows == null || rows.isEmpty()) {
            throw new IllegalStateException("No enabled chat model found in platform_admin");
        }
        return toRuntimeConfig(rows.getFirst());
    }

    /**
     * 将数据库查询行映射为运行期模型配置对象。
     *
     * @param row 数据库查询行
     * @return 运行期模型配置
     */
    private ModelRuntimeConfig toRuntimeConfig(Map<String, Object> row) {
        UUID id = toUuid(row.get("id"));
        UUID providerId = toUuid(row.get("provider_id"));
        int contextWindow = row.get("context_window") instanceof Number n ? n.intValue() : 32768;
        return new ModelRuntimeConfig(
                id,
                providerId,
                row.get("provider_name") != null ? String.valueOf(row.get("provider_name")) : null,
                row.get("provider_type") != null ? String.valueOf(row.get("provider_type")) : null,
                row.get("base_url") != null ? String.valueOf(row.get("base_url")) : null,
                row.get("api_key") != null ? String.valueOf(row.get("api_key")) : null,
                row.get("model_name") != null ? String.valueOf(row.get("model_name")) : null,
                row.get("display_name") != null ? String.valueOf(row.get("display_name")) : null,
                row.get("model_type") != null ? String.valueOf(row.get("model_type")) : null,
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
