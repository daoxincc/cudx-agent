package com.cudx.cloud.api.admin.dto;

import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;

import java.util.Map;
import java.util.UUID;

/**
 * 运行期模型配置 DTO，用于 {@code cudx-platform-admin} 向 {@code cudx-agent-runtime} 下发模型连接与能力参数。
 *
 * @param modelDefinitionId   模型定义主键 ID
 * @param providerId          所属供应商主键 ID
 * @param providerName        供应商显示名称
 * @param providerType        供应商协议类型（OPENAI_COMPATIBLE / OLLAMA）
 * @param baseUrl             模型服务基础地址
 * @param apiKey              访问密钥（Ollama 可为空）
 * @param modelName           实际调用的模型标识（如 gpt-4o、qwen2.5:7b）
 * @param displayName         前端展示名称
 * @param modelType           模型用途（CHAT / EMBEDDING / RERANK）
 * @param supportsToolCalling 是否支持工具调用（Function Calling）
 * @param supportsThinking    是否支持推理思考输出（Thinking）
 * @param contextWindow       上下文窗口大小（Token 数）
 * @param defaultParams       默认推理参数（如 temperature 等）
 * @param maxOutputTokens     最大输出 Token 上限（可为空，为空时由调用方使用场景默认值）
 */
public record ModelRuntimeConfig(
        UUID modelDefinitionId,
        UUID providerId,
        String providerName,
        ModelProviderType providerType,
        String baseUrl,
        String apiKey,
        String modelName,
        String displayName,
        ModelType modelType,
        boolean supportsToolCalling,
        boolean supportsThinking,
        int contextWindow,
        Map<String, Object> defaultParams,
        Integer maxOutputTokens
) {
    /**
     * 兼容构造器：未显式指定 {@code maxOutputTokens} 时置为 {@code null}。
     */
    public ModelRuntimeConfig(
            UUID modelDefinitionId,
            UUID providerId,
            String providerName,
            ModelProviderType providerType,
            String baseUrl,
            String apiKey,
            String modelName,
            String displayName,
            ModelType modelType,
            boolean supportsToolCalling,
            boolean supportsThinking,
            int contextWindow,
            Map<String, Object> defaultParams
    ) {
        this(modelDefinitionId, providerId, providerName, providerType, baseUrl, apiKey,
                modelName, displayName, modelType, supportsToolCalling, supportsThinking,
                contextWindow, defaultParams, null);
    }
}
