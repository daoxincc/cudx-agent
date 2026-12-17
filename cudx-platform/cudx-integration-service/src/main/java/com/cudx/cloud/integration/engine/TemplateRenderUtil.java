package com.cudx.cloud.integration.engine;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外部接口参数模板插值工具，支持 {@code {{key}}} 及嵌套路径 {@code {{order.id}}} 替换。
 */
public final class TemplateRenderUtil {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*}}");

    private TemplateRenderUtil() {}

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
