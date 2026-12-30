package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * HTML 文档格式解析器。
 * <p>
 * 剔除脚本/样式/导航噪声节点，按 DOM 顺序提取标题层级、段落、列表、代码块、图文混排图注（{@code figure}/{@code img}）
 * 以及保留 {@code colspan}/{@code rowspan} 合并结构的表格块。
 */
@Component
public class HtmlFormatParser implements FormatDocumentParser {

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of("html", "htm");
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) {
        String raw = new String(ctx.bytes(), StandardCharsets.UTF_8);
        Document doc = Jsoup.parse(raw);
        doc.select("script, style, noscript, nav, footer").remove();
        List<DocumentBlock> blocks = new ArrayList<>();
        Deque<StructuredParserSupport.HeadingEntry> headingStack = new ArrayDeque<>();
        int order = 0;

        Elements nodes = doc.body() != null
                ? doc.body().select("h1, h2, h3, h4, h5, h6, p, pre, table, li, figure, img")
                : new Elements();
        for (Element el : nodes) {
            String tag = el.tagName().toLowerCase(Locale.ROOT);
            if (tag.startsWith("h") && tag.length() == 2 && Character.isDigit(tag.charAt(1))) {
                String title = el.text().trim();
                if (!title.isEmpty()) {
                    int level = tag.charAt(1) - '0';
                    StructuredParserSupport.pushHeading(headingStack, level, title);
                    blocks.add(new DocumentBlock(
                            order++, BlockType.HEADING, level, StructuredParserSupport.snapshotPath(headingStack),
                            null, "#".repeat(level) + " " + title, List.of(), Map.of()
                    ));
                }
            } else if ("table".equals(tag)) {
                StructuredParserSupport.TableExtraction ext = extractHtmlTable(el);
                if (!ext.markdown().isBlank()) {
                    Map<String, Object> extra = ext.hasMergedCells()
                            ? Map.of("tableFormat", "html", "hasMergedCells", true) : Map.of();
                    blocks.add(new DocumentBlock(
                            order++, BlockType.TABLE, 0, StructuredParserSupport.snapshotPath(headingStack),
                            null, ext.markdown(), ext.headers(), extra
                    ));
                }
            } else if ("pre".equals(tag)) {
                String codeText = el.text().trim();
                if (!codeText.isEmpty()) {
                    blocks.add(new DocumentBlock(
                            order++, BlockType.CODE, 0, StructuredParserSupport.snapshotPath(headingStack),
                            null, "```\n" + codeText + "\n```", List.of(), Map.of()
                    ));
                }
            } else if ("figure".equals(tag)) {
                String figureAnchor = extractFigureAnchor(el);
                if (!figureAnchor.isEmpty()) {
                    blocks.add(DocumentBlock.ofText(order++, BlockType.PARAGRAPH,
                            StructuredParserSupport.snapshotPath(headingStack), figureAnchor));
                }
            } else if ("img".equals(tag)) {
                if (el.closest("figure") != null || el.closest("table") != null) {
                    continue;
                }
                String imgAnchor = StructuredParserSupport.formatImageAnchor(el.attr("alt"), el.attr("title"));
                if (!imgAnchor.isEmpty()) {
                    blocks.add(DocumentBlock.ofText(order++, BlockType.PARAGRAPH,
                            StructuredParserSupport.snapshotPath(headingStack), imgAnchor));
                }
            } else if (el.closest("table") == null && el.closest("figure") == null) {
                String text = el.text().trim();
                if (!text.isEmpty()) {
                    BlockType type = "li".equals(tag) ? BlockType.LIST : BlockType.PARAGRAPH;
                    blocks.add(DocumentBlock.ofText(order++, type,
                            StructuredParserSupport.snapshotPath(headingStack), text));
                }
            }
        }
        if (blocks.isEmpty()) {
            String fallback = doc.text().trim();
            if (!fallback.isEmpty()) {
                blocks.add(DocumentBlock.ofText(0, BlockType.PARAGRAPH, List.of(), fallback));
            }
        }
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), 0, Map.of(), blocks);
    }

    /**
     * 提取 {@code <figure>} 图文混排块中的图片说明与图注。
     *
     * @param figureEl HTML {@code <figure>} 元素节点
     * @return 规范化后的图片锚点文本；无有效说明时返回空字符串
     */
    private String extractFigureAnchor(Element figureEl) {
        Element caption = figureEl.selectFirst("figcaption");
        Element img = figureEl.selectFirst("img");
        String capText = caption != null ? caption.text().trim() : "";
        String altText = img != null ? img.attr("alt").trim() : "";
        if (!capText.isEmpty() && !altText.isEmpty() && !capText.equals(altText)) {
            return StructuredParserSupport.formatImageAnchor(altText + " - " + capText, "");
        }
        return StructuredParserSupport.formatImageAnchor(!capText.isEmpty() ? capText : altText, "");
    }

    /**
     * 将 HTML 表格节点转换为无损结构（含合并单元格时保留 colspan/rowspan HTML，否则转 Markdown）。
     *
     * @param tableEl HTML {@code <table>} 元素节点
     * @return 结构化表格提取结果
     */
    private StructuredParserSupport.TableExtraction extractHtmlTable(Element tableEl) {
        List<List<StructuredParserSupport.TableCellData>> rows = new ArrayList<>();
        for (Element tr : tableEl.select("tr")) {
            List<StructuredParserSupport.TableCellData> cells = new ArrayList<>();
            boolean hasText = false;
            for (Element cell : tr.select("th, td")) {
                String text = cell.text().trim();
                if (!text.isEmpty()) {
                    hasText = true;
                }
                int rowSpan = parseSpanAttr(cell.attr("rowspan"));
                int colSpan = parseSpanAttr(cell.attr("colspan"));
                boolean isHeader = "th".equalsIgnoreCase(cell.tagName());
                cells.add(new StructuredParserSupport.TableCellData(text, rowSpan, colSpan, isHeader));
            }
            if (hasText || !cells.isEmpty()) {
                rows.add(cells);
            }
        }
        return StructuredParserSupport.buildStructuredTable(rows);
    }

    /**
     * 安全解析表格单元格的 colspan / rowspan 整数属性。
     *
     * @param raw 原始属性字符串
     * @return 解析后的跨度值（最小为 1）
     */
    private int parseSpanAttr(String raw) {
        if (raw == null || raw.isBlank()) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ex) {
            return 1;
        }
    }
}
