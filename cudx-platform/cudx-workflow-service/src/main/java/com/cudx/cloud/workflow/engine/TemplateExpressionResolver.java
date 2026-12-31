package com.cudx.cloud.workflow.engine;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工作流上下文变量模板解析器。
 * <p>
 * 支持在 Prompt、条件分支、通知文案中通过 {@code {{start.amount}}} 或 {@code {{ai_1.riskLevel}}}
 * 语法引用流程全局上下文变量。
 */
@Component
public class TemplateExpressionResolver {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*}}");

    /**
     * 将字符串模板中的 {@code {{path}}} 占位符替换为上下文中的实际值。
     *
     * @param template  原始模板字符串
     * @param variables 流程上下文变量映射
     * @return 渲染后的字符串
     */
    public String render(String template, Map<String, Object> variables) {
        if (template == null || template.isEmpty() || variables == null || variables.isEmpty()) {
            return template != null ? template : "";
        }
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String path = matcher.group(1);
            Object val = resolvePath(path, variables);
            String replacement = val != null ? String.valueOf(val) : "";
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 按点分隔路径（如 {@code start.amount} 或 {@code ai_1.riskLevel}）从嵌套 Map 中提取值。
     *
     * @param path      点分隔变量路径
     * @param variables 根变量映射
     * @return 解析到的对象值，路径不存在返回 null
     */
    @SuppressWarnings("unchecked")
    public Object resolvePath(String path, Map<String, Object> variables) {
        if (path == null || path.isBlank() || variables == null) {
            return null;
        }
        String cleanPath = path.trim();
        if (cleanPath.startsWith("{{") && cleanPath.endsWith("}}")) {
            cleanPath = cleanPath.substring(2, cleanPath.length() - 2).trim();
        }
        String[] segments = cleanPath.split("\\.");
        Object current = variables;
        for (int i = 0; i < segments.length; i++) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            // 兼容存量带点表单字段（如 start.cost.total 中 start Map 直接包含键 "cost.total"）
            if (i < segments.length - 1) {
                String remainingKey = joinFrom(segments, i);
                if (map.containsKey(remainingKey)) {
                    return map.get(remainingKey);
                }
            }
            current = map.get(segments[i]);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    /**
     * 从指定下标开始用点号拼接剩余路径段。
     *
     * @param segments   路径段数组
     * @param startIndex 起始下标
     * @return 拼接后的剩余路径键名
     */
    private String joinFrom(String[] segments, int startIndex) {
        StringBuilder sb = new StringBuilder(segments[startIndex]);
        for (int i = startIndex + 1; i < segments.length; i++) {
            sb.append('.').append(segments[i]);
        }
        return sb.toString();
    }
}
