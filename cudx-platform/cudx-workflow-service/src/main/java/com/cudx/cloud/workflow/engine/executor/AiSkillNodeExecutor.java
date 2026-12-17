package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.admin.client.PlatformAdminClient;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * AI 技能执行节点（AI_SKILL）。
 * <p>
 * 从 {@code cudx-agent-runtime} 技能中心加载指定已上线技能的指令规范，结合流程上下文渲染输入并调用对话模型执行。
 */
@Slf4j
@Component
public class AiSkillNodeExecutor implements NodeExecutor {

    private final RestClient agentRuntimeClient;
    private final PlatformAdminClient platformAdminClient;
    private final TemplateExpressionResolver expressionResolver;
    private final ObjectMapper objectMapper;

    public AiSkillNodeExecutor(
            @LoadBalanced RestClient.Builder builder,
            PlatformAdminClient platformAdminClient,
            TemplateExpressionResolver expressionResolver,
            ObjectMapper objectMapper
    ) {
        this.agentRuntimeClient = builder.clone().baseUrl("http://cudx-agent-runtime").build();
        this.platformAdminClient = platformAdminClient;
        this.expressionResolver = expressionResolver;
        this.objectMapper = objectMapper;
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.AI_SKILL;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        String skillName = asString(config.get("skillName")).trim();
        if (skillName.isBlank()) {
            throw new IllegalArgumentException("AI 技能节点未配置技能名称（skillName）");
        }
        String inputTpl = asString(config.get("inputTemplate"));
        String userInput = expressionResolver.render(inputTpl, context.variables());
        String modelDefId = asString(config.get("modelDefinitionId")).trim();

        String tenantId = resolveTenantId(context.instance());
        String skillInstruction = fetchSkillInstruction(skillName, context.instance());
        ModelRuntimeConfig modelConfig = resolveModelConfig(modelDefId, tenantId);

        String systemPrompt = "你正在工作流引擎中执行企业技能【" + skillName + "】。请严格遵循以下技能规范并输出清晰结论：\n\n"
                + skillInstruction;
        String finalUserPrompt = userInput.isBlank() ? "请根据技能规范执行分析。" : userInput;

        Map<String, Object> llmResult = invokeModel(modelConfig, systemPrompt, finalUserPrompt);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("skillName", skillName);
        output.put("modelName", modelConfig.modelName());
        output.put("content", llmResult.getOrDefault("content", ""));
        @SuppressWarnings("unchecked")
        Map<String, Object> tokenUsage = (Map<String, Object>) llmResult.getOrDefault("tokenUsage", Map.of());
        return NodeExecutionResult.continueWith(output, tokenUsage);
    }

    private String fetchSkillInstruction(String skillName, WfInstanceEntity instance) {
        try {
            String tenantId = resolveTenantId(instance);
            String userId = (instance != null && instance.getStarterId() != null && !instance.getStarterId().isBlank())
                    ? instance.getStarterId() : "workflow-engine";
            String userName = (instance != null && instance.getStarterName() != null && !instance.getStarterName().isBlank())
                    ? instance.getStarterName() : userId;
            RestClient.RequestHeadersSpec<?> req = agentRuntimeClient.get()
                    .uri("/api/v1/ai-registry/skills/{name}", skillName)
                    .header(AuthHeaderConstants.HEADER_USER_ID, userId)
                    .header(AuthHeaderConstants.HEADER_USER_NAME, userName)
                    .header(AuthHeaderConstants.HEADER_TENANT_ID, tenantId)
                    .header(AuthHeaderConstants.HEADER_USER_PERMISSIONS, "menu:skills,sys:skill:grant");
            if (instance != null && instance.getOrgId() != null) {
                req = req.header(AuthHeaderConstants.HEADER_ORG_ID, instance.getOrgId().toString());
            }
            String raw = req.retrieve().body(String.class);
            JsonNode data = objectMapper.readTree(raw).path("data");
            String instruction = data.path("skillMdContent").asText(data.path("instruction").asText(""));
            if (!instruction.isBlank()) {
                return instruction;
            }
            String desc = data.path("description").asText("");
            return desc.isBlank() ? "执行技能：" + skillName : desc;
        } catch (Exception ex) {
            log.warn("Failed to load skill [{}] from cudx-agent-runtime, fallback to name: {}",
                    skillName, ex.getMessage());
            return "执行技能：" + skillName;
        }
    }

    private ModelRuntimeConfig resolveModelConfig(String modelDefId, String tenantId) {
        UUID modelUuid = parseUuid(modelDefId);
        R<ModelRuntimeConfig> resp = modelUuid != null
                ? platformAdminClient.getRuntimeConfig(modelUuid, tenantId)
                : platformAdminClient.getDefaultRuntimeConfig(tenantId);
        if (resp == null || resp.code() != 0 || resp.data() == null) {
            throw new IllegalStateException("无法获取可用的 AI 模型配置");
        }
        return resp.data();
    }

    private String resolveTenantId(WfInstanceEntity instance) {
        if (instance != null && instance.getTenantId() != null && !instance.getTenantId().isBlank()) {
            return instance.getTenantId().trim();
        }
        return TenantConstants.DEFAULT_TENANT;
    }

    private UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            log.warn("Invalid modelDefinitionId UUID in AI_SKILL node: {}", raw);
            return null;
        }
    }

    private Map<String, Object> invokeModel(ModelRuntimeConfig cfg, String systemPrompt, String userPrompt) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(60));
        RestClient client = RestClient.builder().requestFactory(factory).build();

        String baseUrl = cfg.baseUrl() != null ? cfg.baseUrl().trim() : "";
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        boolean isOllama = ModelProviderType.OLLAMA == cfg.providerType();
        String endpoint = isOllama ? baseUrl + "/api/chat" : baseUrl + "/v1/chat/completions";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.modelName());
        body.put("stream", false);
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        ));

        RestClient.RequestBodySpec spec = client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON);
        if (!isOllama && cfg.apiKey() != null && !cfg.apiKey().isBlank()) {
            spec.header("Authorization", "Bearer " + cfg.apiKey().trim());
        }
        String raw = spec.body(body).retrieve().body(String.class);

        Map<String, Object> result = new LinkedHashMap<>();
        try {
            JsonNode root = objectMapper.readTree(raw);
            String content = isOllama
                    ? root.path("message").path("content").asText("")
                    : root.path("choices").path(0).path("message").path("content").asText("");
            result.put("content", content);

            Map<String, Object> usage = new LinkedHashMap<>();
            if (!isOllama && root.has("usage")) {
                usage.put("promptTokens", root.path("usage").path("prompt_tokens").asInt(0));
                usage.put("completionTokens", root.path("usage").path("completion_tokens").asInt(0));
                usage.put("totalTokens", root.path("usage").path("total_tokens").asInt(0));
            }
            result.put("tokenUsage", usage);
        } catch (Exception ex) {
            log.warn("Failed to parse AI_SKILL model response: {}", ex.getMessage());
            result.put("content", raw != null ? raw : "");
            result.put("tokenUsage", Map.of());
        }
        return result;
    }

    private String asString(Object raw) {
        return raw != null ? String.valueOf(raw) : "";
    }
}
