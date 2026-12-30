package com.cudx.cloud.api.workflow.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工作流 AI 节点请求构造器单源真相（SSOT）。
 * <p>
 * 由生产节点 {@code AiAgentNodeExecutor}、工作流内部契约接口 {@code WorkflowInternalController}
 * 以及发布门禁评测执行器 {@code RuntimeSnapshotEvalCaseExecutor} 共同复用，
 * 保证给定同一节点配置与上下文变量时，评测与生产发往 Runtime 的
 * {@code systemPrompt}、{@code userPrompt}、{@code variables}、{@code enableTools}、{@code outputJson}
 * 逐字段完全一致。
 */
public final class WorkflowAiNodeRequestBuilder {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*}}");

    /** 私有构造器，禁止外部实例化 */
    private WorkflowAiNodeRequestBuilder() {
    }

    /**
     * 从工作流节点的原始 {@code config} Map 解析出标准化 {@link WorkflowAiNodeContractDTO}。
     *
     * @param nodeId   节点 ID
     * @param nodeName 节点名称
     * @param config   节点配置 Map
     * @return 标准化 AI 节点契约
     */
    public static WorkflowAiNodeContractDTO fromNodeConfig(
            String nodeId,
            String nodeName,
            Map<String, Object> config
    ) {
        Map<String, Object> cfg = config != null ? config : Map.of();
        boolean controlledProposalOnly = Boolean.TRUE.equals(cfg.get("controlledProposalOnly"));
        boolean outputJson = controlledProposalOnly || Boolean.TRUE.equals(cfg.get("outputJson"));
        boolean enableTools = !controlledProposalOnly && !Boolean.FALSE.equals(cfg.get("enableTools"));
        List<String> requiredFields = extractRequiredFields(cfg.get("requiredFields"));
        Map<String, String> variableTemplates = extractVariableTemplates(cfg.get("variables"));
        return new WorkflowAiNodeContractDTO(
                nodeId,
                nodeName,
                parseUuid(cfg.get("agentAppId")),
                asTrimmedString(cfg.get("agentAppCode")),
                controlledProposalOnly,
                outputJson,
                enableTools,
                requiredFields,
                asString(cfg.get("inputTemplate")),
                variableTemplates
        );
    }

    /**
     * 基于绑定工作流节点的契约与上下文变量，构造与生产完全一致的 Runtime 请求参数。
     *
     * @param contract    工作流 AI 节点契约
     * @param contextVars 上下文变量映射
     * @return 渲染后的请求参数对象
     */
    public static BuiltNodeRequest buildFromNodeContract(
            WorkflowAiNodeContractDTO contract,
            Map<String, Object> contextVars
    ) {
        Map<String, Object> safeContext = contextVars != null ? contextVars : Map.of();
        String renderedInput = renderTemplate(contract.inputTemplate(), safeContext);
        Map<String, Object> renderedVars = new LinkedHashMap<>();
        if (contract.variableTemplates() != null && !contract.variableTemplates().isEmpty()) {
            for (Map.Entry<String, String> entry : contract.variableTemplates().entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String key = entry.getKey().trim();
                if (!key.isEmpty()) {
                    renderedVars.put(key, renderTemplate(entry.getValue(), safeContext));
                }
            }
        }
        boolean effectiveEnableTools = !contract.controlledProposalOnly() && contract.enableTools();
        boolean effectiveOutputJson = contract.controlledProposalOnly() || contract.outputJson();
        List<String> reqFields = contract.requiredFields() != null ? contract.requiredFields() : List.of();
        // 生产 AI_AGENT 节点不传入额外 systemPrompt，完全由冻结 Agent 版本自身的系统提示词驱动
        return new BuiltNodeRequest(
                null,
                renderedInput,
                renderedVars,
                effectiveEnableTools,
                effectiveOutputJson,
                reqFields
        );
    }

    /**
     * 将模板中的 {@code {{path}}} 占位符按上下文嵌套变量映射进行渲染（与 {@code TemplateExpressionResolver} 等价）。
     *
     * @param template    原始模板字符串
     * @param contextVars 上下文变量映射
     * @return 渲染结果
     */
    public static String renderTemplate(String template, Map<String, Object> contextVars) {
        if (template == null || template.isEmpty() || contextVars == null || contextVars.isEmpty()) {
            return template != null ? template : "";
        }
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String path = matcher.group(1);
            Object val = resolvePath(path, contextVars);
            String replacement = val != null ? String.valueOf(val) : "";
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 按点分路径逐层从嵌套上下文变量映射中解析目标值。
     *
     * @param path      点分属性路径（如 {@code order.id}）
     * @param variables 上下文变量映射
     * @return 解析到的变量值，路径不存在时返回 {@code null}
     */
    private static Object resolvePath(String path, Map<String, Object> variables) {
        if (path == null || path.isBlank() || variables == null) {
            return null;
        }
        String[] segments = path.trim().split("\\.");
        Object current = variables;
        for (String segment : segments) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(segment);
            } else {
                return null;
            }
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    /**
     * 从节点配置中提取去重且非空的必需输出字段列表。
     *
     * @param raw 原始配置对象
     * @return 不可变必需字段列表
     */
    private static List<String> extractRequiredFields(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> fields = new ArrayList<>();
        for (Object item : list) {
            if (item == null) {
                continue;
            }
            String f = String.valueOf(item).trim();
            if (!f.isEmpty() && !fields.contains(f)) {
                fields.add(f);
            }
        }
        return List.copyOf(fields);
    }

    /**
     * 从节点配置中提取变量名到模板字符串的有序映射。
     *
     * @param raw 原始配置对象
     * @return 变量模板映射
     */
    private static Map<String, String> extractVariableTemplates(Object raw) {
        if (!(raw instanceof Map<?, ?> map) || map.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String key = String.valueOf(entry.getKey()).trim();
            if (!key.isEmpty()) {
                out.put(key, asString(entry.getValue()));
            }
        }
        return out;
    }

    /**
     * 安全解析原始对象为 {@link UUID}，为空或格式非法时返回 {@code null}。
     *
     * @param raw 原始对象
     * @return 解析后的 UUID 或 {@code null}
     */
    private static UUID parseUuid(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 将对象转换为去首尾空白的字符串，为空时返回空串。
     *
     * @param raw 原始对象
     * @return 去空白字符串
     */
    private static String asTrimmedString(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    /**
     * 将对象转换为字符串，为空时返回空串。
     *
     * @param raw 原始对象
     * @return 字符串表示
     */
    private static String asString(Object raw) {
        return raw != null ? String.valueOf(raw) : "";
    }

    /**
     * 共享构造出的 Runtime 请求核心参数。
     *
     * @param systemPrompt   附加系统提示词（生产 AI_AGENT 节点恒为 {@code null}）
     * @param userPrompt     渲染后的用户输入正文
     * @param variables      渲染后的模板变量映射
     * @param enableTools    是否启用工具调用
     * @param outputJson     是否强制结构化 JSON 输出
     * @param requiredFields 必需 JSON 字段列表
     */
    public record BuiltNodeRequest(
            String systemPrompt,
            String userPrompt,
            Map<String, Object> variables,
            boolean enableTools,
            boolean outputJson,
            List<String> requiredFields
    ) {
    }
}
