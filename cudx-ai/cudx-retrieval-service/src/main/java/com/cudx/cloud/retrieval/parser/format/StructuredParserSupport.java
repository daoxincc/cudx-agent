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

    /** 表格提取中间结果（Markdown 或保留合并结构的 HTML 文本、表头列列表及是否含合并单元格）。 */
    public record TableExtraction(String markdown, List<String> headers, boolean hasMergedCells) {
        /** 兼容无合并标记的两参构造器。 */
        public TableExtraction(String markdown, List<String> headers) {
            this(markdown, headers, false);
        }
    }

    /** 结构化表格单元格模型（支持跨行/跨列合并信息）。 */
    public record TableCellData(String text, int rowSpan, int colSpan, boolean header) {}

    /** 禁止外部实例化解析辅助工具类。 */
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

    /**
     * 构建结构化表格：若包含跨行/跨列合并单元格则输出无损 HTML {@code <table>}，否则输出简洁 Markdown 表格。
     */
    public static TableExtraction buildStructuredTable(List<List<TableCellData>> rows) {
        if (rows == null || rows.isEmpty()) {
            return new TableExtraction("", List.of(), false);
        }
        boolean hasMerged = false;
        for (List<TableCellData> row : rows) {
            for (TableCellData cell : row) {
                if (cell.rowSpan() > 1 || cell.colSpan() > 1) {
                    hasMerged = true;
                    break;
                }
            }
            if (hasMerged) {
                break;
            }
        }
        if (!hasMerged) {
            List<List<String>> plainRows = rows.stream()
                    .map(r -> r.stream().map(c -> sanitizeTableCell(c.text())).toList())
                    .toList();
            return buildMarkdownTable(plainRows);
        }
        List<String> headers = rows.getFirst().stream()
                .map(c -> sanitizeTableCell(c.text()))
                .filter(s -> !s.isEmpty())
                .toList();
        StringBuilder sb = new StringBuilder("<table>\n");
        for (int r = 0; r < rows.size(); r++) {
            sb.append("  <tr>");
            for (TableCellData cell : rows.get(r)) {
                String tag = (r == 0 || cell.header()) ? "th" : "td";
                sb.append('<').append(tag);
                if (cell.rowSpan() > 1) {
                    sb.append(" rowspan=\"").append(cell.rowSpan()).append('"');
                }
                if (cell.colSpan() > 1) {
                    sb.append(" colspan=\"").append(cell.colSpan()).append('"');
                }
                sb.append('>').append(escapeHtml(sanitizeHtmlCellText(cell.text()))).append("</").append(tag).append('>');
            }
            sb.append("</tr>\n");
        }
        sb.append("</table>");
        return new TableExtraction(sb.toString(), headers, true);
    }

    /** 规范化图文混排中的图片语义锚点文本。 */
    public static String formatImageAnchor(String description, String fallbackName) {
        String label = (description != null && !description.isBlank()) ? description.trim()
                : (fallbackName != null && !fallbackName.isBlank() ? fallbackName.trim() : "");
        if (label.isEmpty()) {
            return "";
        }
        return "[图片：" + normalizeLineBreaks(label).replace('\n', ' ').trim() + "]";
    }

    /**
     * 清洗 HTML 表格单元格中的换行与多余空白。
     *
     * @param raw 原始单元格文本
     * @return 清洗后的单行单元格文本
     */
    private static String sanitizeHtmlCellText(String raw) {
        if (raw == null) {
            return "";
        }
        return normalizeLineBreaks(raw).replace('\n', ' ').trim();
    }

    /**
     * 对 HTML 特殊字符进行基础转义。
     *
     * @param text 待转义文本
     * @return 转义后的安全 HTML 文本
     */
    private static String escapeHtml(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
