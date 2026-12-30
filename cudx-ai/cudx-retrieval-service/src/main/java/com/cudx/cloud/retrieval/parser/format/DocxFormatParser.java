package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFPicture;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTVMerge;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Word（.docx）文档格式解析器。
 * <p>
 * 严格按 {@code getBodyElements()} 顺序交错解析段落、内嵌图片锚点与复杂合并表格（自动识别 {@code gridSpan} / {@code vMerge} 合并单元格并无损转为 HTML 表格）。
 */
@Component
public class DocxFormatParser implements FormatDocumentParser {

    private static final Pattern WORD_HEADING_STYLE = Pattern.compile("^(?:heading|标题)[\\s_-]?([1-6])$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** 可变单元格构建节点（用于跨行 vMerge 向下累计 rowSpan）。 */
    private static final class MutableCell {
        private final String text;
        private final int colSpan;
        private final boolean header;
        private int rowSpan = 1;

        /**
         * 构造可变单元格构建节点。
         *
         * @param text    单元格纯文本内容
         * @param colSpan 跨列合并数量
         * @param header  是否为表头单元格
         */
        private MutableCell(String text, int colSpan, boolean header) {
            this.text = text;
            this.colSpan = colSpan;
            this.header = header;
        }
    }

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of("docx");
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) throws IOException {
        List<DocumentBlock> blocks = new ArrayList<>();
        Deque<StructuredParserSupport.HeadingEntry> headingStack = new ArrayDeque<>();
        int order = 0;
        int mergedTableCount = 0;
        int imageAnchorCount = 0;

        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(ctx.bytes()))) {
            for (IBodyElement element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String text = paragraph.getText() != null ? paragraph.getText().trim() : "";
                    List<String> picAnchors = extractParagraphImages(paragraph);
                    imageAnchorCount += picAnchors.size();
                    if (text.isEmpty() && picAnchors.isEmpty()) {
                        continue;
                    }
                    String combined = combineParagraphAndImages(text, picAnchors);
                    int headingLevel = detectWordHeadingLevel(paragraph);
                    if (headingLevel > 0 && !text.isEmpty()) {
                        StructuredParserSupport.pushHeading(headingStack, headingLevel, text);
                        blocks.add(new DocumentBlock(
                                order++, BlockType.HEADING, headingLevel, StructuredParserSupport.snapshotPath(headingStack),
                                null, "#".repeat(headingLevel) + " " + text, List.of(), Map.of()
                        ));
                    } else {
                        blocks.add(DocumentBlock.ofText(order++, BlockType.PARAGRAPH,
                                StructuredParserSupport.snapshotPath(headingStack), combined));
                    }
                } else if (element instanceof XWPFTable table) {
                    StructuredParserSupport.TableExtraction extracted = extractWordTable(table);
                    if (!extracted.markdown().isBlank()) {
                        if (extracted.hasMergedCells()) {
                            mergedTableCount++;
                        }
                        Map<String, Object> extra = extracted.hasMergedCells()
                                ? Map.of("tableFormat", "html", "hasMergedCells", true) : Map.of();
                        blocks.add(new DocumentBlock(
                                order++, BlockType.TABLE, 0, StructuredParserSupport.snapshotPath(headingStack),
                                null, extracted.markdown(), extracted.headers(), extra
                        ));
                    }
                }
            }
        }
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), 0,
                Map.of("mergedTableCount", mergedTableCount, "imageAnchorCount", imageAnchorCount), blocks);
    }

    /**
     * 提取段落中内嵌图片的描述或文件名作为图文混排上下文锚点。
     *
     * @param paragraph Word 段落对象
     * @return 规范化后的图片锚点文本列表
     */
    private List<String> extractParagraphImages(XWPFParagraph paragraph) {
        List<String> anchors = new ArrayList<>();
        for (XWPFRun run : paragraph.getRuns()) {
            for (XWPFPicture picture : run.getEmbeddedPictures()) {
                String desc = picture.getDescription();
                String fileName = picture.getPictureData() != null ? picture.getPictureData().getFileName() : "";
                String anchor = StructuredParserSupport.formatImageAnchor(desc, fileName);
                if (!anchor.isEmpty()) {
                    anchors.add(anchor);
                }
            }
        }
        return anchors;
    }

    /**
     * 合并段落正文与同段落内嵌图片锚点。
     *
     * @param text    段落纯文本内容
     * @param anchors 同段落内嵌图片锚点列表
     * @return 合并后的段落展示文本
     */
    private String combineParagraphAndImages(String text, List<String> anchors) {
        if (anchors.isEmpty()) {
            return text;
        }
        String joinedAnchors = String.join(" ", anchors);
        return text.isEmpty() ? joinedAnchors : (text + "\n" + joinedAnchors);
    }

    /**
     * 检测 Word 段落样式是否为标题（Heading1~6 / 标题 1~6）。
     *
     * @param paragraph Word 段落对象
     * @return 标题层级（1~6）；非标题段落返回 0
     */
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

    /**
     * 提取 Word 表格（支持跨列 gridSpan 与跨行 vMerge 合并单元格）。
     *
     * @param table Word 表格对象
     * @return 结构化表格提取结果
     */
    private StructuredParserSupport.TableExtraction extractWordTable(XWPFTable table) {
        List<List<MutableCell>> rowGrid = new ArrayList<>();
        Map<Integer, MutableCell> activeVerticalSpan = new HashMap<>();

        List<XWPFTableRow> tableRows = table.getRows();
        for (int r = 0; r < tableRows.size(); r++) {
            XWPFTableRow row = tableRows.get(r);
            List<MutableCell> cells = new ArrayList<>();
            boolean hasText = false;
            int colCursor = 0;

            for (XWPFTableCell cell : row.getTableCells()) {
                int colSpan = readGridSpan(cell);
                VMergeState vState = readVMergeState(cell);
                if (vState == VMergeState.CONTINUE) {
                    MutableCell root = activeVerticalSpan.get(colCursor);
                    if (root != null) {
                        root.rowSpan++;
                    }
                    colCursor += colSpan;
                    continue;
                }
                String val = cell.getText() != null ? cell.getText().trim() : "";
                if (!val.isEmpty()) {
                    hasText = true;
                }
                MutableCell mc = new MutableCell(val, colSpan, r == 0);
                cells.add(mc);
                if (vState == VMergeState.RESTART) {
                    for (int c = colCursor; c < colCursor + colSpan; c++) {
                        activeVerticalSpan.put(c, mc);
                    }
                } else {
                    for (int c = colCursor; c < colCursor + colSpan; c++) {
                        activeVerticalSpan.remove(c);
                    }
                }
                colCursor += colSpan;
            }
            if (hasText || !cells.isEmpty()) {
                rowGrid.add(cells);
            }
        }

        List<List<StructuredParserSupport.TableCellData>> structured = rowGrid.stream()
                .filter(row -> !row.isEmpty())
                .map(row -> row.stream()
                        .map(mc -> new StructuredParserSupport.TableCellData(mc.text, mc.rowSpan, mc.colSpan, mc.header))
                        .toList())
                .toList();
        return StructuredParserSupport.buildStructuredTable(structured);
    }

    /**
     * 读取单元格水平合并跨度（gridSpan）。
     *
     * @param cell Word 表格单元格对象
     * @return 水平跨列数（最小为 1）
     */
    private int readGridSpan(XWPFTableCell cell) {
        CTTcPr tcPr = cell.getCTTc() != null ? cell.getCTTc().getTcPr() : null;
        if (tcPr != null && tcPr.isSetGridSpan() && tcPr.getGridSpan().getVal() != null) {
            return Math.max(1, tcPr.getGridSpan().getVal().intValue());
        }
        return 1;
    }

    /** 垂直合并状态枚举。 */
    private enum VMergeState {
        NONE, RESTART, CONTINUE
    }

    /**
     * 读取单元格垂直合并标记（vMerge）。
     *
     * @param cell Word 表格单元格对象
     * @return 垂直合并状态枚举值
     */
    private VMergeState readVMergeState(XWPFTableCell cell) {
        CTTcPr tcPr = cell.getCTTc() != null ? cell.getCTTc().getTcPr() : null;
        if (tcPr == null || !tcPr.isSetVMerge()) {
            return VMergeState.NONE;
        }
        CTVMerge vMerge = tcPr.getVMerge();
        if (vMerge.isSetVal() && STMerge.RESTART.equals(vMerge.getVal())) {
            return VMergeState.RESTART;
        }
        return VMergeState.CONTINUE;
    }
}
