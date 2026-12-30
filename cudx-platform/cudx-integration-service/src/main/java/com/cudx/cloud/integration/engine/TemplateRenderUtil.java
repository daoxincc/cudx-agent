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

    /** 禁止外部实例化模板渲染工具类。 */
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
     * 渲染 JSON 模板字符串（自动对替换值执行 JSON 字符串安全转义，防止参数中的引号或控制字符破坏结构或注入额外字段）。
     *
     * @param template JSON 模板
     * @param params   参数 Map
     * @return 渲染后的安全 JSON 文本
     */
    public static String renderJson(String template, Map<String, Object> params) {
        return renderWithMode(template, params, EscapeMode.JSON);
    }

    /**
     * 渲染模板字符串（不做转义，适用于 URL Path / Query / Header 文本）。
     *
     * @param template 原始模板
     * @param params   参数 Map
     * @return 渲染结果
     */
    public static String render(String template, Map<String, Object> params) {
        return renderWithMode(template, params, EscapeMode.NONE);
    }

    /**
     * 渲染 XML 模板字符串（自动对替换值执行 XML 实体转义，适用于 SOAP 信封）。
     *
     * @param template XML 模板
     * @param params   参数 Map
     * @return 渲染后的 XML
     */
    public static String renderXml(String template, Map<String, Object> params) {
        return renderWithMode(template, params, EscapeMode.XML);
    }

    private enum EscapeMode {
        NONE, XML, JSON
    }

    /**
     * 按指定转义模式执行模板占位符插值替换。
     *
     * @param template 原始模板文本
     * @param params   输入参数 Map
     * @param mode     转义模式（无转义 / XML / JSON）
     * @return 渲染后的安全文本
     */
    private static String renderWithMode(String template, Map<String, Object> params, EscapeMode mode) {
        if (template == null || template.isEmpty() || params == null || params.isEmpty()) {
            return template == null ? "" : template;
        }
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String path = matcher.group(1);
            Object resolved = resolvePath(params, path);
            String replacement = resolved == null ? "" : String.valueOf(resolved);
            // 按目标协议类型执行上下文敏感转义，防止参数值注入额外结构或破坏报文
            if (mode == EscapeMode.XML) {
                replacement = escapeXml(replacement);
            } else if (mode == EscapeMode.JSON) {
                replacement = escapeJson(replacement);
            }
            // 使用 quoteReplacement 避免参数值中的 $ 或 \ 被正则引擎误解释为反向引用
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

    /**
     * 对 XML 文本节点中的特殊保留字符执行标准实体转义。
     *
     * @param input 原始参数文本
     * @return 转义后的安全 XML 文本
     */
    private static String escapeXml(String input) {
        return input
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    /**
     * 对 JSON 字符串字面量中的引号、反斜杠及控制字符执行转义。
     *
     * @param input 原始参数文本
     * @return 转义后的安全 JSON 字符串片段
     */
    private static String escapeJson(String input) {
        StringBuilder sb = new StringBuilder(input.length() + 8);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
