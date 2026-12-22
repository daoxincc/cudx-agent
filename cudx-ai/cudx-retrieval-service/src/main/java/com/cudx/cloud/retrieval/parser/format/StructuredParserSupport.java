package com.cudx.cloud.retrieval.parser.format;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 本地结构化格式解析器共享无状态辅助工具。
 * <p>
 * 统一封装章节标题面包屑栈维护、Markdown 表格构建与表头提取、表格单元格转义以及非法控制字符清洗，
 * 避免各格式解析器重复实现。
 */
public final class StructuredParserSupport {

    /** 匹配数据库存储非法控制字符（保留 Tab、LF、CR，剥离 NUL 等控制符） */
    private static final Pattern ILLEGAL_CONTROL_CHARS = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

    /** 标题层级栈元素。 */
    public record HeadingEntry(int level, String title) {}

    /** 表格提取中间结果（Markdown 文本与表头列列表）。 */
    public record TableExtraction(String markdown, List<String> headers) {}

    private StructuredParserSupport() {
    }

    /** 更新章节标题面包屑栈。 */
    public static void pushHeading(Deque<HeadingEntry> stack, int level, String title) {
        while (!stack.isEmpty() && stack.peekLast().level() >= level) {
            stack.pollLast();
        }
        stack.addLast(new HeadingEntry(level, title));
    }

    /** 快照当前章节标题路径列表。 */
    public static List<String> snapshotPath(Deque<HeadingEntry> stack) {
        if (stack.isEmpty()) {
            return List.of();
        }
        return stack.stream().map(HeadingEntry::title).toList();
    }

    /** 将二维单元格列表构建为标准 Markdown 表格并提取表头。 */
    public static TableExtraction buildMarkdownTable(List<List<String>> rows) {
        if (rows == null || rows.isEmpty()) {
            return new TableExtraction("", List.of());
        }
        int colCount = rows.stream().mapToInt(List::size).max().orElse(0);
        if (colCount == 0) {
            return new TableExtraction("", List.of());
        }
        List<String> headers = normalizeRowWidth(rows.getFirst(), colCount);
        StringBuilder sb = new StringBuilder();
        sb.append("| ").append(String.join(" | ", headers)).append(" |\n");
        sb.append("| ");
        for (int i = 0; i < colCount; i++) {
            if (i > 0) {
                sb.append(" | ");
            }
            sb.append("---");
        }
        sb.append(" |\n");
        for (int r = 1; r < rows.size(); r++) {
            List<String> normalizedRow = normalizeRowWidth(rows.get(r), colCount);
            sb.append("| ").append(String.join(" | ", normalizedRow)).append(" |\n");
        }
        return new TableExtraction(sb.toString().trim(), headers);
    }

    /** 补齐单行单元格数量以对齐列宽。 */
    public static List<String> normalizeRowWidth(List<String> row, int colCount) {
        List<String> out = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            out.add(i < row.size() ? row.get(i) : "");
        }
        return out;
    }

    /** 清洗单元格文本中的换行与竖线，避免破坏 Markdown 表格结构。 */
    public static String sanitizeTableCell(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\r\n", " ").replace("\n", " ").replace("\r", " ")
                .replace("|", "\\|").trim();
    }

    /** 清洗非法控制字符（含 UTF-8 禁用的 NUL 字节）并统一文本换行符为 {@code \n}。 */
    public static String normalizeLineBreaks(String input) {
        if (input == null) {
            return "";
        }
        String sanitized = ILLEGAL_CONTROL_CHARS.matcher(input).replaceAll("");
        return sanitized.replace("\r\n", "\n").replace("\r", "\n");
    }

    /** 从 Markdown 表格文本的首行提取表头列列表。 */
    public static List<String> extractMarkdownTableHeaders(String tableMarkdown) {
        String[] lines = tableMarkdown.split("\n");
        if (lines.length == 0) {
            return List.of();
        }
        String first = lines[0].trim();
        if (first.startsWith("|")) {
            first = first.substring(1);
        }
        if (first.endsWith("|")) {
            first = first.substring(0, first.length() - 1);
        }
        List<String> headers = new ArrayList<>();
        for (String col : first.split("\\|")) {
            headers.add(col.trim());
        }
        return headers;
    }
}
