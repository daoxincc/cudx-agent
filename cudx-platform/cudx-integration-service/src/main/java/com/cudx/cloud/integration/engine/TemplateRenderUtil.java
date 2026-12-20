package com.cudx.cloud.integration.engine;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外部接口参数模板插值工具，支持 {@code {{key}}} 及嵌套路径 {@code {{order.id}}} 替换。
 */
public final class TemplateRenderUtil {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]{1,64})\\s*}}");

    private TemplateRenderUtil() {}

    /**
     * 从一组模板文本中提取去重保序的占位符参数名称列表。
     *
     * @param templates 路径、Query、Header、Body 等模板文本
     * @return 提取出的参数名称列表
     */
    public static List<String> extractParamNames(String... templates) {
        if (templates == null || templates.length == 0) {
            return List.of();
        }
        Set<String> params = new LinkedHashSet<>();
        for (String tpl : templates) {
            if (tpl == null || tpl.isBlank()) {
                continue;
            }
            Matcher matcher = PLACEHOLDER_PATTERN.matcher(tpl);
            while (matcher.find()) {
                params.add(matcher.group(1));
            }
        }
        return new ArrayList<>(params);
    }

    /**
     * 渲染模板字符串（不做 XML 转义，适用于 URL / Header / Query / JSON Body）。
     *
     * @param template 原始模板
     * @param params   参数 Map
     * @return 渲染结果
     */
    public static String render(String template, Map<String, Object> params) {
        return render(template, params, false);
    }

    /**
     * 渲染 XML 模板字符串（自动对替换值执行 XML 实体转义，适用于 SOAP 信封）。
     *
     * @param template XML 模板
     * @param params   参数 Map
     * @return 渲染后的 XML
     */
    public static String renderXml(String template, Map<String, Object> params) {
        return render(template, params, true);
    }

    private static String render(String template, Map<String, Object> params, boolean xmlEscape) {
        if (template == null || template.isEmpty() || params == null || params.isEmpty()) {
            return template == null ? "" : template;
        }
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String path = matcher.group(1);
            Object resolved = resolvePath(params, path);
            String replacement = resolved == null ? "" : String.valueOf(resolved);
            if (xmlEscape) {
                replacement = escapeXml(replacement);
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 按点分路径从嵌套 Map 中提取值。
     *
     * @param source 数据源 Map
     * @param path   点分路径（如 {@code data.orderNo}）
     * @return 匹配的值，未找到返回 null
     */
    public static Object resolvePath(Map<String, Object> source, String path) {
        if (source == null || path == null || path.isBlank()) {
            return null;
        }
        if (source.containsKey(path)) {
            return source.get(path);
        }
        String[] parts = path.split("\\.");
        Object current = source;
        for (String part : parts) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(part);
            } else {
                return null;
            }
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private static String escapeXml(String input) {
        return input
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
