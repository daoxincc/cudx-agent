package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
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
 * 严格使用候选发布包冻结的 {@code baseUrl}、解密 {@code apiKey}、{@code modelName}，
 * 以及与运行时完全一致的系统提示词、用户模板渲染（{@code {{input}}}）和模型推理参数（{@code temperature} / {@code top_p} / {@code max_tokens}）
 * 向真实模型推理端点发送 {@code /chat/completions} 请求，杜绝评测与运行配置不一致。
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

        String endpoint = resolveChatCompletionsUrl(snapshotModelConfig.baseUrl());
        String rawInput = evalCase.promptInput() != null ? evalCase.promptInput() : "";
        String effectiveSystemPrompt = (frozenAgentConfig != null && frozenAgentConfig.systemPrompt() != null
                && !frozenAgentConfig.systemPrompt().isBlank())
                ? frozenAgentConfig.systemPrompt()
                : (bundle.getPromptSnapshot() != null ? bundle.getPromptSnapshot() : "");
        String effectiveUserPrompt = (frozenAgentConfig != null && frozenAgentConfig.userPromptTemplate() != null
                && !frozenAgentConfig.userPromptTemplate().isBlank())
                ? frozenAgentConfig.userPromptTemplate().replace("{{input}}", rawInput)
                : rawInput;

        List<Map<String, String>> messages = new ArrayList<>();
        if (!effectiveSystemPrompt.isBlank()) {
            messages.add(Map.of("role", "system", "content", effectiveSystemPrompt));
        }
        messages.add(Map.of("role", "user", "content", effectiveUserPrompt));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", snapshotModelConfig.modelName());
        body.put("messages", messages);
        Map<String, Object> modelParams = frozenAgentConfig != null && frozenAgentConfig.modelParams() != null
                ? frozenAgentConfig.modelParams() : Map.of();
        body.put("temperature", modelParams.getOrDefault("temperature", 0.0));
        if (modelParams.get("topP") != null) {
            body.put("top_p", modelParams.get("topP"));
        }
        if (modelParams.get("maxTokens") != null) {
            body.put("max_tokens", modelParams.get("maxTokens"));
        }

        try {
            RestClient.RequestBodySpec req = restClient.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON);
            if (snapshotModelConfig.apiKey() != null && !snapshotModelConfig.apiKey().isBlank()) {
                req.header(HttpHeaders.AUTHORIZATION, "Bearer " + snapshotModelConfig.apiKey());
            }
            String rawResp = req.body(body).retrieve().body(String.class);
            String actualOutput = extractAssistantContent(rawResp);
            if (actualOutput.isBlank()) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), false, "", "真实模型推理返回空内容");
            }
            String expected = evalCase.expectedKeyword() != null ? evalCase.expectedKeyword().trim() : "";
            if (expected.isEmpty()) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), false, actualOutput, "评测用例缺少期望断言关键词（expectedKeyword），拒绝通过");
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

    private String resolveChatCompletionsUrl(String baseUrl) {
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        return trimmed + "/chat/completions";
    }

    private String extractAssistantContent(String rawResp) {
        if (rawResp == null || rawResp.isBlank()) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(rawResp);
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
