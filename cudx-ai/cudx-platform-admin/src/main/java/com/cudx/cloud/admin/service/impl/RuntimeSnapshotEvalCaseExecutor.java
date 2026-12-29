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
        // 与生产运行时 UnifiedAiExecutionServiceImpl.resolveAgentAppMode 保持完全一致的变量渲染与系统提示词叠加逻辑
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
