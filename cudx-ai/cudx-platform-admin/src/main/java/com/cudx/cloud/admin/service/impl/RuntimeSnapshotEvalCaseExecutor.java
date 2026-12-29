package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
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
 * 基于不可变模型快照（{@link ModelRuntimeConfig}）的真实候选模型服务端评测执行器（Wave 1 G3）。
 * <p>
 * 严格使用候选发布包冻结的 {@code baseUrl}、解密 {@code apiKey}、{@code modelName} 与 {@code promptSnapshot}
 * 向真实模型推理端点发送 {@code /chat/completions} 请求，并依据模型实际返回内容校验期望关键字，
 * 杜绝未经过真实推理的伪评测通过发布门禁。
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
        if (snapshotModelConfig == null
                || snapshotModelConfig.baseUrl() == null || snapshotModelConfig.baseUrl().isBlank()
                || snapshotModelConfig.modelName() == null || snapshotModelConfig.modelName().isBlank()) {
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(), false, "", "不可变模型快照配置不完整，拒绝评测通过");
        }

        String endpoint = resolveChatCompletionsUrl(snapshotModelConfig.baseUrl());
        List<Map<String, String>> messages = new ArrayList<>();
        if (bundle.getPromptSnapshot() != null && !bundle.getPromptSnapshot().isBlank()) {
            messages.add(Map.of("role", "system", "content", bundle.getPromptSnapshot()));
        }
        messages.add(Map.of("role", "user", "content",
                evalCase.promptInput() != null ? evalCase.promptInput() : ""));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", snapshotModelConfig.modelName());
        body.put("messages", messages);
        body.put("temperature", 0.0);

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
