package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于不可变模型快照（{@link ModelRuntimeConfig}）与冻结 Agent 运行配置（{@link AgentAppRuntimeConfig}）
 * 的真实候选模型服务端评测执行器（Wave 1 G3）。
 * <p>
 * 与生产 {@code DynamicChatModelFactory} / {@code UnifiedAiExecutionServiceImpl} 保持完全一致的调用协议与参数构建：
 * <ul>
 *   <li>合并 {@code snapshotModelConfig.defaultParams()} 与 {@code frozenAgentConfig.modelParams()}（后者优先），
 *       缺省 {@code temperature}/{@code topP} 不强制覆写为 {@code 0.0}，并应用 {@code maxTokens} 或 {@code maxOutputTokens}；</li>
 *   <li>按 {@link ModelProviderType} 选择协议：{@link ModelProviderType#OLLAMA} 走原生 {@code /api/chat}（{@code num_predict}），
 *       OpenAI 兼容协议走 {@code /chat/completions}（{@code max_tokens}）；</li>
 *   <li>执行与生产一致的多变量 {@code {{var}}} 模板渲染与系统提示词叠加。</li>
 * </ul>
 */
@Slf4j
@Component
public class RuntimeSnapshotEvalCaseExecutor implements ReleaseBundleGateService.EvalCaseExecutor {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public RuntimeSnapshotEvalCaseExecutor(ObjectMapper objectMapper) {
        this.restClient = RestClient.builder().build();
        this.objectMapper = objectMapper;
    }

    @Override
    public ReleaseBundleGateService.EvalCaseOutcome executeCase(
            ReleaseCandidateBundleEntity bundle,
            ModelRuntimeConfig snapshotModelConfig,
            ReleaseBundleGateService.EvalCaseInput evalCase
    ) {
        return executeCaseWithRuntimeConfig(bundle, snapshotModelConfig, null, evalCase);
    }

    @Override
    public ReleaseBundleGateService.EvalCaseOutcome executeCaseWithRuntimeConfig(
            ReleaseCandidateBundleEntity bundle,
            ModelRuntimeConfig snapshotModelConfig,
            AgentAppRuntimeConfig frozenAgentConfig,
            ReleaseBundleGateService.EvalCaseInput evalCase
    ) {
        if (snapshotModelConfig == null
                || snapshotModelConfig.baseUrl() == null || snapshotModelConfig.baseUrl().isBlank()
                || snapshotModelConfig.modelName() == null || snapshotModelConfig.modelName().isBlank()) {
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(), false, "", "不可变模型快照配置不完整，拒绝评测通过");
        }

        String rawInput = evalCase.promptInput() != null ? evalCase.promptInput() : "";
        Map<String, Object> vars = new LinkedHashMap<>();
        if (evalCase.variables() != null && !evalCase.variables().isEmpty()) {
            vars.putAll(evalCase.variables());
        }
        if (!rawInput.isBlank()) {
            vars.putIfAbsent("input", rawInput);
        }
        String agentSystemPrompt = (frozenAgentConfig != null && frozenAgentConfig.systemPrompt() != null)
                ? applyTemplateVariables(frozenAgentConfig.systemPrompt(), vars)
                : "";
        String nodeSystemPrompt = bundle.getPromptSnapshot() != null
                ? applyTemplateVariables(bundle.getPromptSnapshot(), vars)
                : "";
        String effectiveSystemPrompt = appendBlock(agentSystemPrompt, nodeSystemPrompt);
        if (evalCase.requireJson()) {
            effectiveSystemPrompt = appendBlock(effectiveSystemPrompt,
                    "请严格仅输出一个合法的 JSON 对象（不要附加解释性前后缀或 Markdown 代码块）。");
        }

        String effectiveUserPrompt;
        if (frozenAgentConfig != null && frozenAgentConfig.userPromptTemplate() != null
                && !frozenAgentConfig.userPromptTemplate().isBlank()) {
            effectiveUserPrompt = applyTemplateVariables(frozenAgentConfig.userPromptTemplate(), vars);
        } else {
            effectiveUserPrompt = !rawInput.isBlank() ? rawInput : "请根据当前上下文完成分析与处理。";
        }

        List<Map<String, String>> messages = new ArrayList<>();
        if (!effectiveSystemPrompt.isBlank()) {
            messages.add(Map.of("role", "system", "content", effectiveSystemPrompt));
        }
        messages.add(Map.of("role", "user", "content", effectiveUserPrompt));

        // 与 DynamicChatModelFactory.createChatModel 完全一致的默认参数合并与 maxOutputTokens 回退
        Map<String, Object> mergedParams = mergeParams(
                snapshotModelConfig.defaultParams(),
                frozenAgentConfig != null ? frozenAgentConfig.modelParams() : Map.of());
        Double temperature = toDouble(mergedParams.get("temperature"));
        Double topP = toDouble(mergedParams.get("topP"));
        Integer maxTokens = toPositiveInt(mergedParams.get("maxTokens"));
        if (maxTokens == null && snapshotModelConfig.maxOutputTokens() != null
                && snapshotModelConfig.maxOutputTokens() > 0) {
            maxTokens = snapshotModelConfig.maxOutputTokens();
        }

        boolean isOllama = ModelProviderType.OLLAMA == snapshotModelConfig.providerType();
        String endpoint = isOllama
                ? resolveOllamaChatUrl(snapshotModelConfig.baseUrl())
                : resolveChatCompletionsUrl(snapshotModelConfig.baseUrl());
        Map<String, Object> body = isOllama
                ? buildOllamaRequestBody(snapshotModelConfig.modelName(), messages, temperature, topP, maxTokens)
                : buildOpenAiRequestBody(snapshotModelConfig.modelName(), messages, temperature, topP, maxTokens);

        try {
            RestClient.RequestBodySpec req = restClient.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON);
            if (!isOllama && snapshotModelConfig.apiKey() != null && !snapshotModelConfig.apiKey().isBlank()) {
                req.header(HttpHeaders.AUTHORIZATION, "Bearer " + snapshotModelConfig.apiKey());
            }
            String rawResp = req.body(body).retrieve().body(String.class);
            String actualOutput = extractAssistantContent(rawResp, isOllama);
            if (actualOutput.isBlank()) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), false, "", "真实模型推理返回空内容");
            }
            String expected = evalCase.expectedKeyword() != null ? evalCase.expectedKeyword().trim() : "";
            if (expected.isEmpty()) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), false, actualOutput, "评测用例缺少期望断言关键词（expectedKeyword），拒绝通过");
            }
            // P0：与生产受控提案节点 AiAgentNodeExecutor 完全一致的 JSON 契约与 requiredFields 强校验
            if (evalCase.requireJson()) {
                Map<String, Object> parsedJson = tryParseJsonObject(actualOutput);
                if (parsedJson.isEmpty()) {
                    return new ReleaseBundleGateService.EvalCaseOutcome(
                            evalCase.caseId(), false, actualOutput, "模型输出不是有效的结构化 JSON 对象（纯文本无法通过受控提案门禁）");
                }
                List<String> reqFields = evalCase.requiredFields() != null ? evalCase.requiredFields() : List.of();
                for (String field : reqFields) {
                    if (field == null || field.isBlank()) {
                        continue;
                    }
                    String f = field.trim();
                    Object v = parsedJson.get(f);
                    if (v == null || String.valueOf(v).isBlank()) {
                        return new ReleaseBundleGateService.EvalCaseOutcome(
                                evalCase.caseId(), false, actualOutput, "模型结构化 JSON 缺少必需字段: " + f);
                    }
                }
            }
            boolean ok = actualOutput.contains(expected);
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(),
                    ok,
                    actualOutput,
                    ok ? "真实模型推理校验通过" : "模型实际输出未命中期望关键字: " + expected
            );
        } catch (Exception ex) {
            log.warn("Real model eval case {} failed against {}: {}", evalCase.caseId(), endpoint, ex.getMessage());
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(), false, "", "真实模型推理调用失败: " + ex.getMessage());
        }
    }

    private Map<String, Object> buildOpenAiRequestBody(
            String modelName,
            List<Map<String, String>> messages,
            Double temperature,
            Double topP,
            Integer maxTokens
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modelName);
        body.put("messages", messages);
        if (temperature != null) {
            body.put("temperature", temperature);
        }
        if (topP != null) {
            body.put("top_p", topP);
        }
        if (maxTokens != null) {
            body.put("max_tokens", maxTokens);
        }
        return body;
    }

    private Map<String, Object> buildOllamaRequestBody(
            String modelName,
            List<Map<String, String>> messages,
            Double temperature,
            Double topP,
            Integer maxTokens
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modelName);
        body.put("messages", messages);
        body.put("stream", false);
        Map<String, Object> options = new LinkedHashMap<>();
        if (temperature != null) {
            options.put("temperature", temperature);
        }
        if (topP != null) {
            options.put("top_p", topP);
        }
        if (maxTokens != null) {
            options.put("num_predict", maxTokens);
        }
        if (!options.isEmpty()) {
            body.put("options", options);
        }
        return body;
    }

    private String resolveChatCompletionsUrl(String baseUrl) {
        String trimmed = stripTrailingSlashes(baseUrl);
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        return trimmed + "/chat/completions";
    }

    private String resolveOllamaChatUrl(String baseUrl) {
        String trimmed = stripTrailingSlashes(baseUrl);
        if (trimmed.endsWith("/api/chat")) {
            return trimmed;
        }
        return trimmed + "/api/chat";
    }

    private String stripTrailingSlashes(String baseUrl) {
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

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

    /** 与生产运行时 LlmExecutionSupport.applyTemplateVariables 保持一致的 {{var}} 模板渲染。 */
    private String applyTemplateVariables(String template, Map<String, Object> variables) {
        if (template == null || template.isBlank() || variables == null || variables.isEmpty()) {
            return template != null ? template : "";
        }
        String rendered = template;
        for (Map.Entry<String, Object> entry : variables.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String replacement = entry.getValue() != null ? String.valueOf(entry.getValue()) : "";
            rendered = rendered.replace("{{" + entry.getKey() + "}}", replacement);
        }
        return rendered;
    }

    /** 与生产运行时 UnifiedAiExecutionServiceImpl.appendBlock 保持一致的系统提示词叠加逻辑。 */
    private String appendBlock(String base, String extra) {
        String b = base != null ? base.trim() : "";
        String e = extra != null ? extra.trim() : "";
        if (b.isEmpty()) {
            return e;
        }
        if (e.isEmpty() || b.equals(e)) {
            return b;
        }
        return b + "\n\n" + e;
    }

    /** 与生产运行时 LlmExecutionSupport.tryParseJsonObject 保持一致的 JSON 对象解析（支持剥离 ```json 围栏）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> tryParseJsonObject(String content) {
        if (content == null || content.isBlank()) {
            return Map.of();
        }
        String trimmed = content.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline > 0) {
                trimmed = trimmed.substring(firstNewline + 1).trim();
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3).trim();
            }
        }
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return Map.of();
        }
        try {
            JsonNode node = objectMapper.readTree(trimmed);
            if (node == null || !node.isObject() || node.isEmpty()) {
                return Map.of();
            }
            return objectMapper.convertValue(node, Map.class);
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private String extractAssistantContent(String rawResp, boolean isOllama) {
        if (rawResp == null || rawResp.isBlank()) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(rawResp);
            if (isOllama) {
                String ollamaMsg = root.path("message").path("content").asText("");
                if (!ollamaMsg.isBlank()) {
                    return ollamaMsg.trim();
                }
                String ollamaResp = root.path("response").asText("");
                if (!ollamaResp.isBlank()) {
                    return ollamaResp.trim();
                }
            }
            JsonNode choices = root.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                String content = choices.get(0).path("message").path("content").asText("");
                if (!content.isBlank()) {
                    return content.trim();
                }
                String text = choices.get(0).path("text").asText("");
                if (!text.isBlank()) {
                    return text.trim();
                }
            }
            return root.path("content").asText("").trim();
        } catch (Exception ex) {
            return "";
        }
    }
}
