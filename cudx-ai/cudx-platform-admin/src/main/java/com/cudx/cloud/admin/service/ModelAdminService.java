package com.cudx.cloud.admin.service;

import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 模型供应商与模型定义管理业务接口。
 */
public interface ModelAdminService {

    /**
     * 查询所有模型供应商列表（API Key 已脱敏）。
     *
     * @return 模型供应商列表
     */
    List<Map<String, Object>> listProviders();

    /**
     * 新增模型供应商配置。
     *
     * @param name         供应商名称
     * @param providerType 协议类型（OPENAI_COMPATIBLE / OLLAMA）
     * @param baseUrl      服务基础地址
     * @param apiKey       访问密钥（Ollama 可为空）
     * @return 新建供应商 ID
     */
    UUID createProvider(String name, String providerType, String baseUrl, String apiKey);

    /**
     * 删除指定模型供应商及其关联的模型定义。
     *
     * @param providerId 供应商 ID
     */
    void deleteProvider(UUID providerId);

    /**
     * 新增模型定义命令参数。
     *
     * @param providerId          所属供应商 ID
     * @param modelName           实际调用模型标识
     * @param displayName         前端展示名称
     * @param modelType           用途类型（CHAT / EMBEDDING / RERANK）
     * @param supportsToolCalling 是否支持工具调用
     * @param supportsThinking    是否支持深度思考
     * @param isDefault           是否设为默认模型
     */
    record CreateModelCommand(
            UUID providerId,
            String modelName,
            String displayName,
            String modelType,
            boolean supportsToolCalling,
            boolean supportsThinking,
            boolean isDefault
    ) {}

    /**
     * 查询所有模型定义列表（按默认模型优先排序）。
     *
     * @return 模型定义列表
     */
    List<Map<String, Object>> listModels();

    /**
     * 新增模型定义配置。
     *
     * @param cmd 新增模型命令参数
     * @return 新建模型定义 ID
     */
    UUID createModel(CreateModelCommand cmd);

    /**
     * 删除指定模型定义。
     *
     * @param modelId 模型定义 ID
     */
    void deleteModel(UUID modelId);

    /**
     * 探测并同步指定 Ollama 供应商下的本地已安装模型。
     *
     * @param providerId Ollama 供应商 ID
     * @return 本次同步到的模型名称列表
     */
    List<String> syncOllamaModels(UUID providerId);

    /**
     * 按租户解析运行期模型完整配置（仅供内部微服务调用）。
     *
     * @param modelDefinitionId 指定模型定义 ID；为空时解析该租户默认启用的 CHAT 模型
     * @param tenantId          租户标识
     * @return 运行期模型配置
     */
    ModelRuntimeConfig resolveRuntimeConfig(UUID modelDefinitionId, String tenantId);
}
