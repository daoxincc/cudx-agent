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
 * 剔除脚本/样式/导航噪声节点，按 DOM 顺序提取标题层级、段落、列表、代码块与 Markdown 表格块。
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
                ? doc.body().select("h1, h2, h3, h4, h5, h6, p, pre, table, li")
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
                    blocks.add(new DocumentBlock(
                            order++, BlockType.TABLE, 0, StructuredParserSupport.snapshotPath(headingStack),
                            null, ext.markdown(), ext.headers(), Map.of()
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
            } else if (el.closest("table") == null) {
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

    /** 将 HTML 表格节点转换为 Markdown 表格结构。 */
    private StructuredParserSupport.TableExtraction extractHtmlTable(Element tableEl) {
        List<List<String>> rows = new ArrayList<>();
        for (Element tr : tableEl.select("tr")) {
            List<String> cells = new ArrayList<>();
            for (Element cell : tr.select("th, td")) {
                cells.add(StructuredParserSupport.sanitizeTableCell(cell.text()));
            }
            if (cells.stream().anyMatch(c -> !c.isEmpty())) {
                rows.add(cells);
            }
        }
        return StructuredParserSupport.buildMarkdownTable(rows);
    }
}
