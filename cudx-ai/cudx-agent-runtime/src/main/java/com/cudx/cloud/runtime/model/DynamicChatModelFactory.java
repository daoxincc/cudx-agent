package com.cudx.cloud.runtime.model;

import com.cudx.cloud.api.admin.client.PlatformAdminClient;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 动态 ChatModel 工厂。
 * <p>
 * 负责从 {@code cudx-platform-admin} 拉取最新模型运行期配置，并按协议类型
 * （{@code OPENAI_COMPATIBLE} 或 {@code OLLAMA}）动态构建对应的 Spring AI {@link ChatModel} 实例，
 * 支持合并模型默认参数与 Prompt 推荐推理参数（temperature / topP / maxTokens）。
 */
@Service
public class DynamicChatModelFactory {

    private final PlatformAdminClient adminClient;

    /**
     * 构造动态 ChatModel 工厂。
     *
     * @param adminClient 平台控制面声明式 HTTP 客户端
     */
    public DynamicChatModelFactory(PlatformAdminClient adminClient) {
        this.adminClient = adminClient;
    }

    /**
     * 按租户向内部模型治理服务查询运行期模型配置。
     *
     * @param modelDefinitionId 指定模型 ID；为空时获取当前租户默认对话模型
     * @param tenantId          租户标识
     * @return 运行期模型配置
     */
    public ModelRuntimeConfig fetchRuntimeConfig(UUID modelDefinitionId, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 缺少租户上下文，无法解析模型配置
            throw BusinessException.of(RuntimeErrorCode.MODEL_CONFIG_TENANT_REQUIRED);
        }
        R<ModelRuntimeConfig> resp = modelDefinitionId != null
                ? adminClient.getRuntimeConfig(modelDefinitionId, tenantId.trim())
                : adminClient.getDefaultRuntimeConfig(tenantId.trim());
        if (resp == null || resp.data() == null) {
            throw new IllegalStateException("无法获取当前租户可用的对话模型配置");
        }
        return resp.data();
    }

    /**
     * 按不可变模型配置快照 ID 与租户标识查询历史冻结模型配置（Wave 1 G3 在途续跑与回退专用）。
     *
     * @param modelSnapshotId 不可变模型配置快照 ID
     * @param tenantId        租户标识
     * @return 冻结的模型运行期配置
     */
    public ModelRuntimeConfig fetchRuntimeConfigBySnapshot(UUID modelSnapshotId, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 缺少租户上下文，无法解析模型配置快照
            throw BusinessException.of(RuntimeErrorCode.MODEL_SNAPSHOT_TENANT_REQUIRED);
        }
        if (modelSnapshotId == null) {
            return fetchRuntimeConfig(null, tenantId);
        }
        R<ModelRuntimeConfig> resp = adminClient.getRuntimeConfigBySnapshot(modelSnapshotId, tenantId.trim());
        if (resp == null || resp.data() == null) {
            throw new IllegalStateException("无法加载指定的不可变模型配置快照：" + modelSnapshotId);
        }
        return resp.data();
    }

    /**
     * 使用当前线程上下文租户查询运行期模型配置。
     *
     * @param modelDefinitionId 指定模型 ID；为空时获取当前租户默认对话模型
     * @return 运行期模型配置
     */
    public ModelRuntimeConfig fetchRuntimeConfig(UUID modelDefinitionId) {
        UserContext ctx = UserContextHolder.get();
        String tenantId = ctx != null ? ctx.tenantId() : null;
        return fetchRuntimeConfig(modelDefinitionId, tenantId);
    }

    /**
     * 根据运行期配置实例化对应的 {@link ChatModel}。
     *
     * @param cfg 模型运行期配置
     * @return 可直接用于 ChatClient 的 ChatModel 实例
     */
    public ChatModel createChatModel(ModelRuntimeConfig cfg) {
        return createChatModel(cfg, Map.of());
    }

    /**
     * 根据运行期配置与覆盖推理参数（如 Prompt 模板推荐参数）实例化 {@link ChatModel}。
     *
     * @param cfg            模型运行期配置
     * @param overrideParams 覆盖推理参数（支持 temperature / topP / maxTokens）
     * @return 可直接用于 ChatClient 的 ChatModel 实例
     */
    public ChatModel createChatModel(ModelRuntimeConfig cfg, Map<String, Object> overrideParams) {
        Map<String, Object> mergedParams = mergeParams(cfg.defaultParams(), overrideParams);
        Double temperature = toDouble(mergedParams.get("temperature"));
        Double topP = toDouble(mergedParams.get("topP"));
        Integer maxTokens = toPositiveInt(mergedParams.get("maxTokens"));
        if (maxTokens == null && cfg.maxOutputTokens() != null && cfg.maxOutputTokens() > 0) {
            maxTokens = cfg.maxOutputTokens();
        }

        // 1. 本地 Ollama 协议分支
        if (ModelProviderType.OLLAMA == cfg.providerType()) {
            OllamaApi ollamaApi = OllamaApi.builder()
                    .baseUrl(cfg.baseUrl())
                    .build();
            OllamaChatOptions.Builder builder = OllamaChatOptions.builder()
                    .model(cfg.modelName());
            if (temperature != null) {
                builder.temperature(temperature);
            }
            if (topP != null) {
                builder.topP(topP);
            }
            if (maxTokens != null) {
                builder.numPredict(maxTokens);
            }
            return OllamaChatModel.builder()
                    .ollamaApi(ollamaApi)
                    .options(builder.build())
                    .build();
        }
        // 2. OpenAI 兼容协议分支（覆盖 OpenAI / DeepSeek / 通义千问兼容模式 / vLLM 等）
        String apiKey = cfg.apiKey() != null && !cfg.apiKey().isBlank() ? cfg.apiKey() : "no-key";
        OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder()
                .baseUrl(cfg.baseUrl())
                .apiKey(apiKey)
                .model(cfg.modelName())
                .streamUsage(true);
        if (temperature != null) {
            builder.temperature(temperature);
        }
        if (topP != null) {
            builder.topP(topP);
        }
        if (maxTokens != null) {
            builder.maxTokens(maxTokens);
        }
        return OpenAiChatModel.builder()
                .options(builder.build())
                .build();
    }

    /**
     * 合并模型默认参数与覆盖参数（后者优先）。
     *
     * @param defaults  模型默认参数映射
     * @param overrides 覆盖参数映射
     * @return 合并后的参数映射
     */
    private Map<String, Object> mergeParams(Map<String, Object> defaults, Map<String, Object> overrides) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (defaults != null && !defaults.isEmpty()) {
            merged.putAll(defaults);
        }
        if (overrides != null && !overrides.isEmpty()) {
            for (Map.Entry<String, Object> e : overrides.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    merged.put(e.getKey(), e.getValue());
                }
            }
        }
        return merged;
    }

    /**
     * 安全将参数值转换为 Double。
     *
     * @param raw 原始参数值
     * @return 转换后的双精度数值，无法解析或为空时返回 {@code null}
     */
    private Double toDouble(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            if (raw instanceof Number n) {
                return n.doubleValue();
            }
            String s = String.valueOf(raw).trim();
            return s.isEmpty() ? null : Double.parseDouble(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * 安全将参数值转换为正整数。
     *
     * @param raw 原始参数值
     * @return 转换后的正整数，非正数、无法解析或为空时返回 {@code null}
     */
    private Integer toPositiveInt(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            int val = raw instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(raw).trim());
            return val > 0 ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
