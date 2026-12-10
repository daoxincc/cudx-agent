package com.cudx.cloud.admin.service;

import com.cudx.cloud.common.dto.ModelRuntimeConfig;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 模型供应商与模型定义管理业务接口。
 */
public interface ModelAdminService {

    List<Map<String, Object>> listProviders();

    UUID createProvider(String name, String providerType, String baseUrl, String apiKey);

    void deleteProvider(UUID providerId);

    List<Map<String, Object>> listModels();

    UUID createModel(UUID providerId, String modelName, String displayName, String modelType,
                     boolean supportsToolCalling, boolean supportsThinking, boolean isDefault);

    void deleteModel(UUID modelId);

    List<String> syncOllamaModels(UUID providerId);

    ModelRuntimeConfig resolveRuntimeConfig(UUID modelDefinitionId);
}
