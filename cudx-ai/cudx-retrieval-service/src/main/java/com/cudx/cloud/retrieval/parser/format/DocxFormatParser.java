package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Word（.docx）文档格式解析器。
 * <p>
 * 严格按 {@code getBodyElements()} 顺序交错解析段落与表格，自动识别标题样式层级并提取表头元数据。
 */
@Component
public class DocxFormatParser implements FormatDocumentParser {

    private static final Pattern WORD_HEADING_STYLE = Pattern.compile("^(?:heading|标题)[\\s_-]?([1-6])$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of("docx");
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) throws IOException {
        List<DocumentBlock> blocks = new ArrayList<>();
        Deque<StructuredParserSupport.HeadingEntry> headingStack = new ArrayDeque<>();
        int order = 0;
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(ctx.bytes()))) {
            for (IBodyElement element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String text = paragraph.getText() != null ? paragraph.getText().trim() : "";
                    if (text.isEmpty()) {
                        continue;
                    }
                    int headingLevel = detectWordHeadingLevel(paragraph);
                    if (headingLevel > 0) {
                        StructuredParserSupport.pushHeading(headingStack, headingLevel, text);
                        blocks.add(new DocumentBlock(
                                order++, BlockType.HEADING, headingLevel, StructuredParserSupport.snapshotPath(headingStack),
                                null, "#".repeat(headingLevel) + " " + text, List.of(), Map.of()
                        ));
                    } else {
                        blocks.add(DocumentBlock.ofText(order++, BlockType.PARAGRAPH,
                                StructuredParserSupport.snapshotPath(headingStack), text));
                    }
                } else if (element instanceof XWPFTable table) {
                    StructuredParserSupport.TableExtraction extracted = extractWordTable(table);
                    if (!extracted.markdown().isBlank()) {
                        blocks.add(new DocumentBlock(
                                order++, BlockType.TABLE, 0, StructuredParserSupport.snapshotPath(headingStack),
                                null, extracted.markdown(), extracted.headers(), Map.of()
                        ));
                    }
                }
            }
        }
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), 0, Map.of(), blocks);
    }

    /** 检测 Word 段落样式是否为标题（Heading1~6 / 标题 1~6）。 */
    private int detectWordHeadingLevel(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if (style == null || style.isBlank()) {
            return 0;
        }
        Matcher matcher = WORD_HEADING_STYLE.matcher(style.trim());
        if (matcher.matches()) {
            return Integer.parseInt(matcher.group(1));
        }
        return 0;
    }

    /** 提取 Word 表格为标准 Markdown 表格并记录表头。 */
    private StructuredParserSupport.TableExtraction extractWordTable(XWPFTable table) {
        List<List<String>> rows = new ArrayList<>();
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            boolean hasText = false;
            for (XWPFTableCell cell : row.getTableCells()) {
                String val = StructuredParserSupport.sanitizeTableCell(cell.getText());
                if (!val.isEmpty()) {
                    hasText = true;
                }
                cells.add(val);
            }
            if (hasText) {
                rows.add(cells);
            }
        }
        return StructuredParserSupport.buildMarkdownTable(rows);
    }
}
