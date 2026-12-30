package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeMode;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * AI 大模型推理节点执行器（AI_LLM）。
 * <p>
 * 通过 {@link WorkflowAiInvoker} SPI 调用统一 AI 能力引擎，支持两种提示词来源模式：
 * <ul>
 *     <li><b>引用 Prompt 工坊（{@code TEMPLATE}）</b>：按 {@code promptCode} 或 {@code promptVersionId} 渲染受控模板；</li>
 *     <li><b>节点自定义（{@code CUSTOM}）</b>：兼容存量流程，直接渲染节点内手写的 {@code systemPrompt} 与 {@code userPrompt}。</li>
 * </ul>
 * 开启 {@code outputJson} 时自动将结构化 JSON 字段平铺写入节点输出，供下游条件分支直接消费。
 */
@Slf4j
@Component
public class AiLlmNodeExecutor implements NodeExecutor {

    private static final String SOURCE_TEMPLATE = "TEMPLATE";

    private final WorkflowAiInvoker aiInvoker;
    private final TemplateExpressionResolver expressionResolver;
    private final ObjectMapper objectMapper;

    /**
     * 构造 AI 大模型推理节点执行器。
     *
     * @param aiInvoker          工作流 AI 调用 SPI
     * @param expressionResolver 流程上下文模板渲染器
     * @param objectMapper       JSON 序列化工具
     */
    public AiLlmNodeExecutor(WorkflowAiInvoker aiInvoker,
                             TemplateExpressionResolver expressionResolver,
                             ObjectMapper objectMapper) {
        this.aiInvoker = aiInvoker;
        this.expressionResolver = expressionResolver;
        this.objectMapper = objectMapper;
    }

    /** 返回支持的节点类型 {@link WorkflowNodeType#AI_LLM}。 */
    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.AI_LLM;
    }

    /** 执行 AI_LLM 节点推理并写入模型响应、结构化字段与 Token 消耗。 */
    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        String tenantId = resolveTenantId(context);
        String instanceId = context.instance() != null && context.instance().getId() != null
                ? context.instance().getId().toString() : "";
        UUID modelId = parseUuid(config.get("modelDefinitionId"));
        boolean outputJson = Boolean.TRUE.equals(config.get("outputJson"));

        String promptSource = stringVal(config.get("promptSource")).trim();
        String promptCode = stringVal(config.get("promptCode")).trim();
        UUID promptVersionId = parseUuid(config.get("promptVersionId"));
        boolean usePromptWorkshop = SOURCE_TEMPLATE.equalsIgnoreCase(promptSource)
                || (!promptCode.isBlank() || promptVersionId != null);

        WorkflowAiInvoker.WorkflowAiCommand command;
        if (usePromptWorkshop && (!promptCode.isBlank() || promptVersionId != null)) {
            Map<String, Object> renderedVars = renderPromptVariables(config.get("promptVariables"), context.variables());
            String extraUserPrompt = expressionResolver.render(stringVal(config.get("userPrompt")), context.variables());
            command = new WorkflowAiInvoker.WorkflowAiCommand(
                    WorkflowAiInvokeMode.PROMPT.name(), tenantId, instanceId,
                    null, null, promptCode, promptVersionId, null,
                    null, extraUserPrompt, renderedVars, modelId,
                    List.of(), List.of(), false, outputJson
            );
        } else {
            String systemPrompt = expressionResolver.render(stringVal(config.get("systemPrompt")), context.variables());
            String userPrompt = expressionResolver.render(stringVal(config.get("userPrompt")), context.variables());
            if (userPrompt.isBlank()) {
                userPrompt = "请根据当前流程上下文给出处理意见：" + writeJsonSafe(context.variables());
            }
            command = new WorkflowAiInvoker.WorkflowAiCommand(
                    WorkflowAiInvokeMode.DIRECT.name(), tenantId, instanceId,
                    null, null, null, null, null,
                    systemPrompt, userPrompt, Map.of(), modelId,
                    List.of(), List.of(), false, outputJson
            );
        }

        WorkflowAiInvoker.WorkflowAiResult result = aiInvoker.invoke(command);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("runId", result.runId());
        output.put("modelName", result.modelName());
        if (result.promptVersion() != null && !result.promptVersion().isBlank()) {
            output.put("promptVersion", result.promptVersion());
        }
        output.put("text", result.content());
        output.put("estimatedCost", result.estimatedCost());
        if (outputJson && result.structuredData() != null && !result.structuredData().isEmpty()) {
            output.putAll(result.structuredData());
        }
        return NodeExecutionResult.continueWith(output, result.tokenUsage());
    }

    /**
     * 将节点配置的 Prompt 变量映射表用流程上下文依次渲染。
     *
     * @param rawMap 节点配置中的原始 Prompt 变量映射对象
     * @param wfVars 当前流程上下文变量映射
     * @return 渲染后的 Prompt 变量键值对映射
     */
    private Map<String, Object> renderPromptVariables(Object rawMap, Map<String, Object> wfVars) {
        if (!(rawMap instanceof Map<?, ?> map) || map.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> resolved = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String key = String.valueOf(entry.getKey()).trim();
            if (key.isEmpty()) {
                continue;
            }
            String expr = entry.getValue() != null ? String.valueOf(entry.getValue()) : "";
            resolved.put(key, expressionResolver.render(expr, wfVars));
        }
        return resolved;
    }

    /**
     * 解析当前流程实例所属租户标识。
     *
     * @param context 节点执行上下文
     * @return 租户标识，缺失时返回默认租户标识
     */
    private String resolveTenantId(NodeExecutionContext context) {
        if (context.instance() != null && context.instance().getTenantId() != null
                && !context.instance().getTenantId().isBlank()) {
            return context.instance().getTenantId().trim();
        }
        return TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 安全序列化流程变量为 JSON 文本。
     *
     * @param value 待序列化的对象
     * @return JSON 字符串，序列化异常时回退返回 "{}"
     */
    private String writeJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.debug("序列化工作流上下文变量为 JSON 失败: {}", ex.getMessage());
            return "{}";
        }
    }

    /**
     * 安全解析 UUID 字段，非法时记告警并回退为 null。
     *
     * @param raw 原始对象值
     * @return 解析得到的 UUID，为空或格式非法时返回 null
     */
    private UUID parseUuid(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException ex) {
            log.warn("AI_LLM 节点配置中的 UUID 非法，已回退为 null: raw={}", raw);
            return null;
        }
    }

    /**
     * 空安全转字符串。
     *
     * @param value 原始对象值
     * @return 非空字符串，入参为 null 时返回空字符串
     */
    private String stringVal(Object value) {
        return value != null ? String.valueOf(value) : "";
    }
}
