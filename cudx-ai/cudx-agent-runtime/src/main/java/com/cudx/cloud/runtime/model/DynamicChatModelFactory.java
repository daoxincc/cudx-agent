package com.cudx.cloud.runtime.model;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.client.PlatformAdminClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * 动态 ChatModel 工厂。
 * <p>
 * 负责从 {@code cudx-platform-admin} 拉取最新模型运行期配置，并按协议类型
 * （{@code OPENAI_COMPATIBLE} 或 {@code OLLAMA}）动态构建对应的 Spring AI {@link ChatModel} 实例。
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
            throw BusinessException.unauthorized("缺少租户上下文，无法解析模型配置");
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
     * @return 可直接用于 ChatClient / ReactAgent 的 ChatModel 实例
     */
    public ChatModel createChatModel(ModelRuntimeConfig cfg) {
        // 1. 本地 Ollama 协议分支
        if (ModelProviderType.OLLAMA == cfg.providerType()) {
            OllamaApi ollamaApi = OllamaApi.builder()
                    .baseUrl(cfg.baseUrl())
                    .build();
            OllamaChatOptions options = OllamaChatOptions.builder()
                    .model(cfg.modelName())
                    .build();
            return OllamaChatModel.builder()
                    .ollamaApi(ollamaApi)
                    .options(options)
                    .build();
        }
        // 2. OpenAI 兼容协议分支（覆盖 OpenAI / DeepSeek / 通义千问兼容模式 / vLLM 等）
        String apiKey = cfg.apiKey() != null && !cfg.apiKey().isBlank() ? cfg.apiKey() : "no-key";
        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .baseUrl(cfg.baseUrl())
                .apiKey(apiKey)
                .model(cfg.modelName())
                .streamUsage(true)
                .build();
        return OpenAiChatModel.builder()
                .options(options)
                .build();
    }
}
