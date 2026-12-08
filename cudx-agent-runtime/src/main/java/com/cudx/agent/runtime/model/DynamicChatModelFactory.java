package com.cudx.agent.runtime.model;

import com.cudx.agent.common.api.ApiResponse;
import com.cudx.agent.common.dto.ModelRuntimeConfig;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.UUID;

/**
 * 动态 ChatModel 工厂。
 * <p>
 * 负责从 {@code cudx-platform-admin} 拉取最新模型运行期配置，并按协议类型
 * （{@code OPENAI_COMPATIBLE} 或 {@code OLLAMA}）动态构建对应的 Spring AI {@link ChatModel} 实例。
 */
@Service
public class DynamicChatModelFactory {

    private final RestClient adminClient;

    public DynamicChatModelFactory(RestClient.Builder loadBalancedRestClientBuilder) {
        this.adminClient = loadBalancedRestClientBuilder.baseUrl("http://cudx-platform-admin").build();
    }

    /**
     * 通过 Nacos 服务发现向 cudx-platform-admin 查询运行期模型配置。
     *
     * @param modelDefinitionId 指定模型 ID；为空时获取平台默认对话模型
     * @return 运行期模型配置
     */
    public ModelRuntimeConfig fetchRuntimeConfig(UUID modelDefinitionId) {
        String uri = modelDefinitionId != null
                ? "/api/v1/models/runtime/" + modelDefinitionId
                : "/api/v1/models/runtime/default";
        ApiResponse<ModelRuntimeConfig> resp = adminClient.get()
                .uri(uri)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (resp == null || resp.data() == null) {
            throw new IllegalStateException("Failed to resolve model runtime config from cudx-platform-admin");
        }
        return resp.data();
    }

    /**
     * 根据运行期配置实例化对应的 {@link ChatModel}。
     *
     * @param cfg 模型运行期配置
     * @return 可直接用于 ChatClient / ReactAgent 的 ChatModel 实例
     */
    public ChatModel createChatModel(ModelRuntimeConfig cfg) {
        // 1. 本地 Ollama 协议分支
        if ("OLLAMA".equalsIgnoreCase(cfg.providerType())) {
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
