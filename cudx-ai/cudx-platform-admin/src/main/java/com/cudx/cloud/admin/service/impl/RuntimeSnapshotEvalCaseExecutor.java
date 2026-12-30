package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.runtime.client.AiExecutionClient;
import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.api.runtime.enums.AiCallerModule;
import com.cudx.cloud.api.runtime.enums.AiInvokeMode;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeRequestBuilder;
import com.cudx.cloud.api.workflow.ai.WorkflowAiOutputContractValidator;
import com.cudx.cloud.common.api.R;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final AiExecutionClient aiExecutionClient;

    /**
     * 构造本地快照评测执行器（供无 Runtime 服务的独立测试构造使用）。
     *
     * @param objectMapper Jackson 3 对象映射器
     */
    public RuntimeSnapshotEvalCaseExecutor(ObjectMapper objectMapper) {
        this(objectMapper, null);
    }

    /**
     * 构造服务端评测执行器（生产环境自动注入 {@link AiExecutionClient} 复用 Runtime 真实请求构造与推理路径）。
     *
     * @param objectMapper      Jackson 3 对象映射器
     * @param aiExecutionClient 智能体运行时统一内部执行客户端（可选）
     */
    @Autowired
    public RuntimeSnapshotEvalCaseExecutor(
            ObjectMapper objectMapper,
            @Autowired(required = false) AiExecutionClient aiExecutionClient
    ) {
        this.restClient = RestClient.builder().build();
        this.objectMapper = objectMapper;
        this.aiExecutionClient = aiExecutionClient;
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
        if (aiExecutionClient != null) {
            return executeViaRuntimeClient(bundle, frozenAgentConfig, evalCase);
        }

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
            boolean allowJsonContractOnly = isOrdinaryJsonContractOnlyCase(evalCase);
            if (expected.isEmpty() && !allowJsonContractOnly) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), false, actualOutput, "评测用例缺少期望断言关键词（expectedKeyword），拒绝通过");
            }
            // P0：与生产受控提案节点 AiAgentNodeExecutor 共用 WorkflowAiOutputContractValidator（SSOT）
            if (evalCase.requireJson()) {
                Map<String, Object> parsedJson = tryParseJsonObject(actualOutput);
                WorkflowAiOutputContractValidator.ValidationResult contractResult =
                        WorkflowAiOutputContractValidator.validate(true, parsedJson, evalCase.requiredFields());
                if (!contractResult.valid()) {
                    return new ReleaseBundleGateService.EvalCaseOutcome(
                            evalCase.caseId(), false, actualOutput, contractResult.message());
                }
            }
            if (expected.isEmpty()) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), true, actualOutput, "普通 JSON 节点结构化输出契约校验通过");
            }
            boolean ok = actualOutput.contains(expected);
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(),
                    ok,
                    actualOutput,
                    ok ? "真实模型推理校验通过" : "模型实际输出未命中期望关键字: " + expected
            );
        } catch (Exception ex) {
            log.warn("真实模型评测用例 {} 调用 {} 失败: {}", evalCase.caseId(), endpoint, ex.getMessage());
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(), false, "", "真实模型推理调用失败: " + ex.getMessage());
        }
    }

    /**
     * 通过 {@link AiExecutionClient} 直接复用 {@code cudx-agent-runtime} 生产推理请求构造、
     * 不可变快照加载与结构化数据提取，并调用生产同源 {@link WorkflowAiOutputContractValidator} 校验输出。
     *
     * @param bundle            候选发布包实体
     * @param frozenAgentConfig 冻结 Agent 运行期配置
     * @param evalCase          单条评测用例输入
     * @return 单条评测用例执行结果
     */
    private ReleaseBundleGateService.EvalCaseOutcome executeViaRuntimeClient(
            ReleaseCandidateBundleEntity bundle,
            AgentAppRuntimeConfig frozenAgentConfig,
            ReleaseBundleGateService.EvalCaseInput evalCase
    ) {
        String expected = evalCase.expectedKeyword() != null ? evalCase.expectedKeyword().trim() : "";
        boolean allowJsonContractOnly = isOrdinaryJsonContractOnlyCase(evalCase);
        if (expected.isEmpty() && !allowJsonContractOnly) {
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(), false, "", "评测用例缺少期望断言关键词（expectedKeyword），拒绝通过");
        }
        String rawInput = evalCase.promptInput() != null ? evalCase.promptInput() : "";
        Map<String, Object> contextVars = new LinkedHashMap<>();
        if (evalCase.variables() != null && !evalCase.variables().isEmpty()) {
            contextVars.putAll(evalCase.variables());
        }
        if (!rawInput.isBlank()) {
            contextVars.putIfAbsent("input", rawInput);
        }

        // P0：当绑定工作流节点契约时，与生产 AiAgentNodeExecutor 共用 WorkflowAiNodeRequestBuilder（SSOT），
        // 渲染节点 inputTemplate / variableTemplates、按节点配置决定 enableTools，且绝不额外追加 bundle.promptSnapshot
        String effectiveSystemPrompt;
        String effectiveUserPrompt;
        Map<String, Object> effectiveVariables;
        boolean effectiveEnableTools;
        boolean effectiveOutputJson;
        WorkflowAiNodeContractDTO boundNode = evalCase.boundWorkflowNode();
        if (boundNode != null) {
            WorkflowAiNodeRequestBuilder.BuiltNodeRequest built =
                    WorkflowAiNodeRequestBuilder.buildFromNodeContract(boundNode, contextVars);
            effectiveSystemPrompt = built.systemPrompt();
            effectiveUserPrompt = built.userPrompt();
            effectiveVariables = built.variables();
            effectiveEnableTools = built.enableTools();
            effectiveOutputJson = built.outputJson() || evalCase.requireJson();
        } else {
            effectiveSystemPrompt = bundle.getPromptSnapshot();
            effectiveUserPrompt = rawInput;
            effectiveVariables = contextVars;
            effectiveEnableTools = false;
            effectiveOutputJson = evalCase.requireJson();
        }

        String agentCode = frozenAgentConfig != null ? frozenAgentConfig.appCode() : null;
        AiInvokeRequest req = new AiInvokeRequest(
                AiInvokeMode.AGENT_APP,
                bundle.getTenantId(),
                AiCallerModule.EVAL_GATE.name(),
                bundle.getId() != null ? bundle.getId().toString() : evalCase.caseId(),
                bundle.getAgentAppId(),
                agentCode,
                null,
                null,
                null,
                effectiveSystemPrompt,
                effectiveUserPrompt,
                effectiveVariables,
                bundle.getModelDefinitionId(),
                List.of(),
                List.of(),
                effectiveEnableTools,
                effectiveOutputJson,
                null,
                null,
                "release-bundle-eval:" + bundle.getPilotCode(),
                "eval-gate",
                "eval-gate",
                bundle.getId(),
                bundle.getAgentAppVersionId(),
                bundle.getModelSnapshotId()
        );
        try {
            R<AiInvokeResponse> resp = aiExecutionClient.invoke(req);
            if (resp == null || resp.code() != 0 || resp.data() == null) {
                String msg = resp != null && resp.message() != null ? resp.message() : "Runtime 返回空响应";
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), false, "", "Runtime 生产评测调用失败: " + msg);
            }
            AiInvokeResponse data = resp.data();
            String actualOutput = data.content() != null ? data.content() : "";
            if (actualOutput.isBlank()) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), false, "", "Runtime 生产评测返回空内容");
            }
            Map<String, Object> structured = (data.structuredData() != null && !data.structuredData().isEmpty())
                    ? data.structuredData()
                    : tryParseJsonObject(actualOutput);
            WorkflowAiOutputContractValidator.ValidationResult contractResult =
                    WorkflowAiOutputContractValidator.validate(
                            evalCase.requireJson(), structured, evalCase.requiredFields());
            if (!contractResult.valid()) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), false, actualOutput, contractResult.message());
            }
            if (expected.isEmpty()) {
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), true, actualOutput, "Runtime 普通 JSON 节点结构化输出契约校验通过");
            }
            boolean ok = actualOutput.contains(expected);
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(),
                    ok,
                    actualOutput,
                    ok ? "Runtime 生产同源评测校验通过" : "模型实际输出未命中期望关键字: " + expected
            );
        } catch (Exception ex) {
            log.warn("Runtime 生产评测用例 {} 执行失败: bundleId={}, reason={}", evalCase.caseId(), bundle.getId(), ex.getMessage());
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(), false, "", "Runtime 生产评测调用异常: " + ex.getMessage());
        }
    }

    /**
     * 仅对“绑定了普通非受控 AI_AGENT 节点 + 开启 JSON 输出 + 声明了非空必填字段”的用例允许按 JSON 契约替代关键词断言，
     * 杜绝纯文本空断言或受控提案节点绕过关键词校验。
     *
     * @param evalCase 单条评测用例输入
     * @return 允许仅按 JSON 必填字段契约校验时返回 {@code true}
     */
    private boolean isOrdinaryJsonContractOnlyCase(ReleaseBundleGateService.EvalCaseInput evalCase) {
        return evalCase != null
                && evalCase.requireJson()
                && evalCase.requiredFields() != null
                && !evalCase.requiredFields().isEmpty()
                && evalCase.boundWorkflowNode() != null
                && !evalCase.boundWorkflowNode().controlledProposalOnly();
    }

    /**
     * 构造 OpenAI 兼容协议的对话补全请求体。
     *
     * @param modelName   模型名称
     * @param messages    对话消息列表
     * @param temperature 采样温度（可空）
     * @param topP        核采样概率（可空）
     * @param maxTokens   最大输出 Token 数（可空）
     * @return 请求体 Map
     */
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

    /**
     * 构造 Ollama 原生对话接口的非流式请求体。
     *
     * @param modelName   模型名称
     * @param messages    对话消息列表
     * @param temperature 采样温度（可空）
     * @param topP        核采样概率（可空）
     * @param maxTokens   最大预测 Token 数（可空）
     * @return 请求体 Map
     */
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

    /**
     * 补齐 OpenAI 兼容协议的 {@code /chat/completions} 完整接口地址。
     *
     * @param baseUrl 供应商基础地址
     * @return 完整的对话补全 URL
     */
    private String resolveChatCompletionsUrl(String baseUrl) {
        String trimmed = stripTrailingSlashes(baseUrl);
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        return trimmed + "/chat/completions";
    }

    /**
     * 补齐 Ollama 原生协议的 {@code /api/chat} 完整接口地址。
     *
     * @param baseUrl 供应商基础地址
     * @return 完整的 Ollama 对话 URL
     */
    private String resolveOllamaChatUrl(String baseUrl) {
        String trimmed = stripTrailingSlashes(baseUrl);
        if (trimmed.endsWith("/api/chat")) {
            return trimmed;
        }
        return trimmed + "/api/chat";
    }

    /**
     * 去除基础 URL 末尾多余的斜杠。
     *
     * @param baseUrl 原始基础地址
     * @return 去除尾部斜杠后的地址
     */
    private String stripTrailingSlashes(String baseUrl) {
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    /**
     * 合并模型默认参数与冻结覆盖参数（非空覆盖项优先）。
     *
     * @param defaults  模型默认参数
     * @param overrides 覆盖参数
     * @return 合并后的参数 Map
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
     * 安全将原始参数值转换为 {@link Double}，无效格式返回 {@code null}。
     *
     * @param raw 原始对象
     * @return 双精度浮点数或 {@code null}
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
     * 安全将原始参数值转换为正整数，非正数或无效格式返回 {@code null}。
     *
     * @param raw 原始对象
     * @return 正整数或 {@code null}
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

    /**
     * 与生产运行时 LlmExecutionSupport.applyTemplateVariables 保持一致的 {{var}} 模板渲染。
     *
     * @param template  待渲染的模板文本
     * @param variables 变量键值映射
     * @return 渲染替换后的文本
     */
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

    /**
     * 与生产运行时 UnifiedAiExecutionServiceImpl.appendBlock 保持一致的系统提示词叠加逻辑。
     *
     * @param base  基础提示词文本
     * @param extra 附加提示词文本
     * @return 叠加去重后的提示词文本
     */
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

    /**
     * 与生产运行时 LlmExecutionSupport.tryParseJsonObject 保持一致的 JSON 对象解析（支持剥离 ```json 围栏）。
     *
     * @param content 模型输出的原始文本内容
     * @return 解析后的 JSON 键值映射，非合法对象时返回空映射
     */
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

    /**
     * 从 OpenAI 兼容协议或 Ollama 原生 JSON 响应体中提取助手文本内容。
     *
     * @param rawResp  模型原始响应 JSON 字符串
     * @param isOllama 是否为 Ollama 供应商协议
     * @return 提取并裁剪空白后的助手文本，失败返回空串
     */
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
