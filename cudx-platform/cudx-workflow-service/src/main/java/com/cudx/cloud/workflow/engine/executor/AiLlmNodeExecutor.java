package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.admin.client.PlatformAdminClient;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * AI 大模型推理节点执行器。
 * <p>
 * 从平台模型中心拉取指定模型（或默认对话模型）运行期配置，渲染 Prompt 变量模板后调用
 * OpenAI 兼容或 Ollama 接口；开启 {@code outputJson} 时自动提取结构化 JSON 字段写入上下文，
 * 供下游条件分支与审批节点直接消费。
 */
@Slf4j
@Component
public class AiLlmNodeExecutor implements NodeExecutor {

    private final PlatformAdminClient platformAdminClient;
    private final TemplateExpressionResolver expressionResolver;
    private final ObjectMapper objectMapper;
    private final RestClient plainRestClient;

    public AiLlmNodeExecutor(
            PlatformAdminClient platformAdminClient,
            TemplateExpressionResolver expressionResolver,
            ObjectMapper objectMapper
    ) {
        this.platformAdminClient = platformAdminClient;
        this.expressionResolver = expressionResolver;
        this.objectMapper = objectMapper;
        this.plainRestClient = RestClient.builder().build();
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.AI_LLM;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        UUID modelId = parseUuid(config.get("modelDefinitionId"));
        String tenantId = (context.instance() != null && context.instance().getTenantId() != null
                && !context.instance().getTenantId().isBlank())
                ? context.instance().getTenantId().trim()
                : TenantConstants.DEFAULT_TENANT;
        ModelRuntimeConfig modelConfig = resolveModelConfig(modelId, tenantId);

        String systemPrompt = expressionResolver.render(stringVal(config.get("systemPrompt")), context.variables());
        String userPrompt = expressionResolver.render(stringVal(config.get("userPrompt")), context.variables());
        if (userPrompt.isBlank()) {
            userPrompt = "请根据当前流程上下文给出处理意见：" + writeJsonSafe(context.variables());
        }
        boolean outputJson = Boolean.TRUE.equals(config.get("outputJson"));

        LlmInvokeResult invokeResult = ModelProviderType.OLLAMA == modelConfig.providerType()
                ? invokeOllama(modelConfig, systemPrompt, userPrompt)
                : invokeOpenAiCompatible(modelConfig, systemPrompt, userPrompt);

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("modelName", modelConfig.modelName());
        output.put("text", invokeResult.content());

        if (outputJson) {
            Map<String, Object> parsed = tryParseJsonObject(invokeResult.content());
            if (!parsed.isEmpty()) {
                output.putAll(parsed);
            }
        }

        Map<String, Object> tokenUsage = new LinkedHashMap<>();
        tokenUsage.put("promptTokens", invokeResult.promptTokens());
        tokenUsage.put("completionTokens", invokeResult.completionTokens());
        tokenUsage.put("totalTokens", invokeResult.promptTokens() + invokeResult.completionTokens());

        return NodeExecutionResult.continueWith(output, tokenUsage);
    }

    private ModelRuntimeConfig resolveModelConfig(UUID modelId, String tenantId) {
        R<ModelRuntimeConfig> resp = modelId != null
                ? platformAdminClient.getRuntimeConfig(modelId, tenantId)
                : platformAdminClient.getDefaultRuntimeConfig(tenantId);
        if (resp == null || resp.code() != 0 || resp.data() == null) {
            throw new IllegalStateException("无法从模型管理服务获取可用的对话模型配置，请先在模型管理中启用默认对话模型");
        }
        return resp.data();
    }

    private LlmInvokeResult invokeOpenAiCompatible(ModelRuntimeConfig cfg, String systemPrompt, String userPrompt) {
        String baseUrl = trimTrailingSlash(cfg.baseUrl());
        String url = baseUrl.endsWith("/v1") ? baseUrl + "/chat/completions" : baseUrl + "/v1/chat/completions";

        List<Map<String, String>> messages = buildMessages(systemPrompt, userPrompt);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.modelName());
        body.put("messages", messages);
        body.put("stream", false);

        RestClient.RequestBodySpec spec = plainRestClient.post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON);
        if (cfg.apiKey() != null && !cfg.apiKey().isBlank()) {
            spec = spec.header("Authorization", "Bearer " + cfg.apiKey().trim());
        }

        String rawResponse = spec.body(body).retrieve().body(String.class);
        JsonNode root = objectMapper.readTree(rawResponse);
        String content = root.path("choices").path(0).path("message").path("content").asText("");
        int promptTokens = root.path("usage").path("prompt_tokens").asInt(0);
        int completionTokens = root.path("usage").path("completion_tokens").asInt(0);
        return new LlmInvokeResult(content, promptTokens, completionTokens);
    }

    private LlmInvokeResult invokeOllama(ModelRuntimeConfig cfg, String systemPrompt, String userPrompt) {
        String url = trimTrailingSlash(cfg.baseUrl()) + "/api/chat";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.modelName());
        body.put("messages", buildMessages(systemPrompt, userPrompt));
        body.put("stream", false);

        String rawResponse = plainRestClient.post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
        JsonNode root = objectMapper.readTree(rawResponse);
        String content = root.path("message").path("content").asText("");
        int promptTokens = root.path("prompt_eval_count").asInt(0);
        int completionTokens = root.path("eval_count").asInt(0);
        return new LlmInvokeResult(content, promptTokens, completionTokens);
    }

    private List<Map<String, String>> buildMessages(String systemPrompt, String userPrompt) {
        List<Map<String, String>> messages = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(Map.of("role", "system", "content", systemPrompt));
        }
        messages.add(Map.of("role", "user", "content", userPrompt));
        return messages;
    }

    private Map<String, Object> tryParseJsonObject(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        String trimmed = raw.trim();
        int firstBrace = trimmed.indexOf('{');
        int lastBrace = trimmed.lastIndexOf('}');
        if (firstBrace < 0 || lastBrace <= firstBrace) {
            return Map.of();
        }
        String candidate = trimmed.substring(firstBrace, lastBrace + 1);
        try {
            return objectMapper.readValue(candidate, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("Failed to parse AI_LLM structured JSON output: {}", ex.getMessage());
            return Map.of();
        }
    }

    private String writeJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.debug("Failed to serialize workflow variables to JSON: {}", ex.getMessage());
            return "{}";
        }
    }

    private UUID parseUuid(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException ex) {
            log.warn("Invalid modelDefinitionId UUID '{}', fallback to default model", raw);
            return null;
        }
    }

    private String stringVal(Object value) {
        return value != null ? String.valueOf(value) : "";
    }

    private String trimTrailingSlash(String url) {
        if (url == null) {
            return "";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private record LlmInvokeResult(String content, int promptTokens, int completionTokens) {}
}
