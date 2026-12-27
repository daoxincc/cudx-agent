package com.cudx.cloud.admin.service;

import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelType;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 模型供应商与模型定义管理业务接口。
 */
public interface ModelAdminService {

    /**
     * 新增或更新模型供应商命令参数。
     *
     * @param name            供应商名称
     * @param providerType    协议类型（OPENAI_COMPATIBLE / OLLAMA / TEI）
     * @param baseUrl         服务基础地址
     * @param healthCheckPath 可选自定义健康检查相对路径（留空按协议默认探测）
     * @param apiKey          访问密钥（编辑时为空表示保持原密钥不变）
     * @param timeoutMs       请求超时毫秒数（可为空，默认 30000）
     * @param maxRetries      失败最大重试次数（可为空，默认 2）
     */
    record SaveProviderCommand(
            String name,
            String providerType,
            String baseUrl,
            String healthCheckPath,
            String apiKey,
            Integer timeoutMs,
            Integer maxRetries
    ) {}

    /**
     * 新增或更新模型定义命令参数。
     *
     * @param providerId          所属供应商 ID
     * @param modelName           实际调用模型标识
     * @param displayName         前端展示名称
     * @param modelType           用途类型（CHAT / EMBEDDING / RERANK）
     * @param supportsToolCalling 是否支持工具调用
     * @param supportsThinking    是否支持深度思考
     * @param contextWindow       上下文窗口大小
     * @param maxOutputTokens     最大输出 Token 上限（可为空，为空或 ≤0 表示跟随调用场景默认值）
     * @param inputPricePer1k     输入单价（每千 Token）
     * @param outputPricePer1k    输出单价（每千 Token）
     * @param cachedPricePer1k    缓存命中单价（每千 Token）
     * @param currency            计费币种
     * @param rateLimitRpm        每分钟请求数限制
     * @param rateLimitTpm        每分钟 Token 数限制
     * @param isDefault           是否设为默认模型
     */
    record SaveModelCommand(
            UUID providerId,
            String modelName,
            String displayName,
            String modelType,
            boolean supportsToolCalling,
            boolean supportsThinking,
            Integer contextWindow,
            Integer maxOutputTokens,
            BigDecimal inputPricePer1k,
            BigDecimal outputPricePer1k,
            BigDecimal cachedPricePer1k,
            String currency,
            Integer rateLimitRpm,
            Integer rateLimitTpm,
            boolean isDefault
    ) {
        /** 兼容构造器：未显式指定 {@code maxOutputTokens} 时置为 {@code null}。 */
        public SaveModelCommand(
                UUID providerId,
                String modelName,
                String displayName,
                String modelType,
                boolean supportsToolCalling,
                boolean supportsThinking,
                Integer contextWindow,
                BigDecimal inputPricePer1k,
                BigDecimal outputPricePer1k,
                BigDecimal cachedPricePer1k,
                String currency,
                Integer rateLimitRpm,
                Integer rateLimitTpm,
                boolean isDefault
        ) {
            this(providerId, modelName, displayName, modelType, supportsToolCalling, supportsThinking,
                    contextWindow, null, inputPricePer1k, outputPricePer1k, cachedPricePer1k,
                    currency, rateLimitRpm, rateLimitTpm, isDefault);
        }
    }

    /**
     * 供应商连通性检测结果。
     *
     * @param reachable    是否连通
     * @param healthStatus 健康状态（UP / DOWN）
     * @param latencyMs    探测耗时（毫秒）
     * @param message      结果描述
     */
    record ProviderHealthResult(
            boolean reachable,
            String healthStatus,
            long latencyMs,
            String message
    ) {}

    /**
     * 从远程模型供应商发现的候选模型信息。
     *
     * @param modelName           模型调用标识
     * @param displayName         建议展示名称
     * @param modelType           推断用途类型（CHAT / EMBEDDING / RERANK）
     * @param supportsToolCalling 是否支持工具调用
     * @param supportsThinking    是否支持深度思考
     * @param ownedBy             归属方或来源标识（可为空）
     * @param imported            是否已导入当前供应商
     */
    record RemoteModelItem(
            String modelName,
            String displayName,
            String modelType,
            boolean supportsToolCalling,
            boolean supportsThinking,
            String ownedBy,
            boolean imported
    ) {}

    /**
     * 批量导入模型定义单条命令参数。
     *
     * @param modelName           模型调用标识
     * @param displayName         展示名称（可为空，默认取 modelName）
     * @param modelType           用途类型（CHAT / EMBEDDING / RERANK）
     * @param supportsToolCalling 是否支持工具调用
     * @param supportsThinking    是否支持深度思考
     */
    record ImportModelCommand(
            String modelName,
            String displayName,
            String modelType,
            boolean supportsToolCalling,
            boolean supportsThinking
    ) {}

    /**
     * 查询所有模型供应商列表（API Key 已脱敏）。
     *
     * @return 模型供应商列表
     */
    List<Map<String, Object>> listProviders();

    /**
     * 新增模型供应商配置。
     *
     * @param cmd 供应商配置命令
     * @return 新建供应商 ID
     */
    UUID createProvider(SaveProviderCommand cmd);

    /**
     * 更新指定模型供应商配置。
     *
     * @param providerId 供应商 ID
     * @param cmd        供应商配置命令
     */
    void updateProvider(UUID providerId, SaveProviderCommand cmd);

    /**
     * 切换指定模型供应商的启用状态。
     *
     * @param providerId 供应商 ID
     * @param enabled    是否启用
     */
    void toggleProviderEnabled(UUID providerId, boolean enabled);

    /**
     * 对指定模型供应商执行连通性探活，并刷新健康状态。
     *
     * @param providerId 供应商 ID
     * @return 探测结果
     */
    ProviderHealthResult testProviderConnection(UUID providerId);

    /**
     * 删除指定模型供应商及其关联的模型定义。
     *
     * @param providerId 供应商 ID
     */
    void deleteProvider(UUID providerId);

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
    UUID createModel(SaveModelCommand cmd);

    /**
     * 更新指定模型定义配置。
     *
     * @param modelId 模型定义 ID
     * @param cmd     更新模型命令参数
     */
    void updateModel(UUID modelId, SaveModelCommand cmd);

    /**
     * 切换指定模型定义的启用状态。
     *
     * @param modelId 模型定义 ID
     * @param enabled 是否启用
     */
    void toggleModelEnabled(UUID modelId, boolean enabled);

    /**
     * 将指定模型设为当前租户同用途下的默认模型。
     *
     * @param modelId 模型定义 ID
     */
    void setDefaultModel(UUID modelId);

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
     * 拉取指定供应商远程可用的模型列表（同时支持 OpenAI 兼容协议与 Ollama），
     * 并标记哪些模型已在当前租户与供应商下导入。
     *
     * @param providerId 供应商 ID
     * @return 远程候选模型列表
     */
    List<RemoteModelItem> fetchRemoteModels(UUID providerId);

    /**
     * 批量导入用户勾选的模型定义（幂等：已存在同名模型自动跳过）。
     *
     * @param providerId 供应商 ID
     * @param models     勾选导入的模型命令列表
     * @return 本次新导入的模型名称列表
     */
    List<String> importModels(UUID providerId, List<ImportModelCommand> models);

    /**
     * 按租户解析运行期模型完整配置（仅供内部微服务调用）。
     *
     * @param modelDefinitionId 指定模型定义 ID；为空时解析该租户默认启用的 CHAT 模型
     * @param tenantId          租户标识
     * @return 运行期模型配置
     */
    ModelRuntimeConfig resolveRuntimeConfig(UUID modelDefinitionId, String tenantId);

    /**
     * 按租户与模型用途解析默认启用的运行期模型配置（仅供内部微服务调用）。
     *
     * @param modelType 模型用途类型（CHAT / EMBEDDING / RERANK）
     * @param tenantId  租户标识
     * @return 运行期模型配置
     */
    ModelRuntimeConfig resolveDefaultRuntimeConfigByType(ModelType modelType, String tenantId);
}
