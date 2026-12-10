package com.cudx.cloud.admin.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.common.audit.AuditReporter;
import com.cudx.cloud.common.dto.ModelRuntimeConfig;
import org.springframework.jdbc.core.JdbcTemplate;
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

    private final JdbcTemplate jdbcTemplate;
    private final ModelProviderMapper providerMapper;
    private final ModelDefinitionMapper definitionMapper;
    private final AuditReporter auditReporter;
    private final RestClient restClient;

    /**
     * 构造模型管理业务服务实现类。
     *
     * @param jdbcTemplate     JDBC 模板
     * @param providerMapper   模型供应商 Mapper
     * @param definitionMapper 模型定义 Mapper
     * @param auditReporter    审计上报组件
     */
    public ModelAdminServiceImpl(JdbcTemplate jdbcTemplate,
                             ModelProviderMapper providerMapper,
                             ModelDefinitionMapper definitionMapper,
                             AuditReporter auditReporter) {
        this.jdbcTemplate = jdbcTemplate;
        this.providerMapper = providerMapper;
        this.definitionMapper = definitionMapper;
        this.auditReporter = auditReporter;
        this.restClient = RestClient.create();
    }

    /**
     * 查询所有模型供应商列表（API Key 已脱敏）。
     */
    public List<Map<String, Object>> listProviders() {
        return jdbcTemplate.queryForList("""
                SELECT id, name, provider_type, base_url,
                       CASE WHEN api_key IS NOT NULL AND api_key <> '' THEN '******' ELSE '' END AS api_key_masked,
                       enabled, health_status, last_checked_at, created_at, updated_at
                FROM platform_admin.model_provider
                ORDER BY created_at DESC
                """);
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
        UUID id = UUID.randomUUID();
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
    public List<Map<String, Object>> listModels() {
        return jdbcTemplate.queryForList("""
                SELECT d.id, d.provider_id, p.name AS provider_name, p.provider_type, p.base_url,
                       d.model_name, d.display_name, d.model_type, d.supports_tool_calling,
                       d.supports_thinking, d.context_window, d.is_default, d.enabled
                FROM platform_admin.model_definition d
                JOIN platform_admin.model_provider p ON d.provider_id = p.id
                ORDER BY d.is_default DESC, d.created_at DESC
                """);
    }

    /**
     * 新增模型定义；若设为默认模型，会自动取消同用途下的其他默认标记。
     */
    @Override
    public UUID createModel(CreateModelCommand cmd) {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        if (cmd.isDefault()) {
            definitionMapper.update(null, new LambdaUpdateWrapper<ModelDefinitionEntity>()
                    .eq(ModelDefinitionEntity::getModelType, cmd.modelType())
                    .set(ModelDefinitionEntity::getDefaultModel, false));
        }
        ModelDefinitionEntity entity = new ModelDefinitionEntity();
        BeanUtil.copyProperties(cmd, entity, CopyOptions.create().setIgnoreProperties("isDefault"));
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
    @SuppressWarnings("unchecked")
    public List<String> syncOllamaModels(UUID providerId) {
        String baseUrl = jdbcTemplate.queryForObject(
                "SELECT base_url FROM platform_admin.model_provider WHERE id = ? AND provider_type = 'OLLAMA'",
                String.class, providerId);
        if (baseUrl == null) {
            throw new IllegalArgumentException("Ollama provider not found: " + providerId);
        }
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
                    boolean supportsToolCalling = "CHAT".equals(modelType)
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
            return "EMBEDDING";
        }
        if (lowerName.contains("rerank")) {
            return "RERANK";
        }
        return "CHAT";
    }

    /**
     * 解析运行期模型完整配置（供 cudx-agent-runtime 内部调用）。
     *
     * @param modelDefinitionId 指定模型 ID；为空时自动返回默认启用的 CHAT 模型
     * @return 运行期模型配置
     */
    public ModelRuntimeConfig resolveRuntimeConfig(UUID modelDefinitionId) {
        String sql = modelDefinitionId != null
                ? """
                  SELECT d.id, p.id AS provider_id, p.name AS provider_name, p.provider_type, p.base_url, p.api_key,
                         d.model_name, d.display_name, d.model_type, d.supports_tool_calling, d.supports_thinking, d.context_window
                  FROM platform_admin.model_definition d
                  JOIN platform_admin.model_provider p ON d.provider_id = p.id
                  WHERE d.id = ? AND d.enabled = TRUE AND p.enabled = TRUE
                  """
                : """
                  SELECT d.id, p.id AS provider_id, p.name AS provider_name, p.provider_type, p.base_url, p.api_key,
                         d.model_name, d.display_name, d.model_type, d.supports_tool_calling, d.supports_thinking, d.context_window
                  FROM platform_admin.model_definition d
                  JOIN platform_admin.model_provider p ON d.provider_id = p.id
                  WHERE d.model_type = 'CHAT' AND d.enabled = TRUE AND p.enabled = TRUE
                  ORDER BY d.is_default DESC, d.created_at ASC
                  LIMIT 1
                  """;

        List<ModelRuntimeConfig> list = modelDefinitionId != null
                ? jdbcTemplate.query(sql, (rs, i) -> new ModelRuntimeConfig(
                rs.getObject("id", UUID.class),
                rs.getObject("provider_id", UUID.class),
                rs.getString("provider_name"),
                rs.getString("provider_type"),
                rs.getString("base_url"),
                rs.getString("api_key"),
                rs.getString("model_name"),
                rs.getString("display_name"),
                rs.getString("model_type"),
                rs.getBoolean("supports_tool_calling"),
                rs.getBoolean("supports_thinking"),
                rs.getInt("context_window"),
                Map.of()
        ), modelDefinitionId)
                : jdbcTemplate.query(sql, (rs, i) -> new ModelRuntimeConfig(
                rs.getObject("id", UUID.class),
                rs.getObject("provider_id", UUID.class),
                rs.getString("provider_name"),
                rs.getString("provider_type"),
                rs.getString("base_url"),
                rs.getString("api_key"),
                rs.getString("model_name"),
                rs.getString("display_name"),
                rs.getString("model_type"),
                rs.getBoolean("supports_tool_calling"),
                rs.getBoolean("supports_thinking"),
                rs.getInt("context_window"),
                Map.of()
        ));

        if (list.isEmpty()) {
            throw new IllegalStateException("No enabled chat model found in platform_admin");
        }
        return list.getFirst();
    }
}
