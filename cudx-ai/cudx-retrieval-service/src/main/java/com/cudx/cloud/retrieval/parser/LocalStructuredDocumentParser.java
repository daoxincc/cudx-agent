package com.cudx.cloud.retrieval.parser;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.enums.ParseMode;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地结构化文档解析器（默认解析引擎，零外部依赖）。
 * <p>
 * 将 PDF / Word (.docx) / Excel (.xlsx) / PPT (.pptx) / Markdown / HTML / 纯文本统一解析为
 * {@link ParsedDocument} 结构化语义块，核心改进：
 * <ul>
 *     <li>Word 严格按 {@code getBodyElements()} 顺序交错解析段落与表格，识别标题样式层级；</li>
 *     <li>Excel 自动识别表头行并保留 {@code tableHeaders}，大表按行组切分并自动复写表头；</li>
 *     <li>PDF 逐页提取并记录页码，自动识别并剔除高频重复页眉、页脚与页码行；</li>
 *     <li>Markdown / HTML 保留标题树、代码块与表格语义块。</li>
 * </ul>
 */
@Component
public class LocalStructuredDocumentParser implements DocumentParser {

    private static final Pattern MD_HEADING_PATTERN = Pattern.compile("^(#{1,6})[ \\t]++([^\\r\\n]++)$");
    private static final Pattern WORD_HEADING_STYLE = Pattern.compile("^(?:heading|标题)[\\s_-]?([1-6])$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PAGE_NO_NOISE_PATTERN = Pattern.compile(
            "^(?:[-—–\\s]*\\d{1,4}[-—–\\s]*|第\\s*\\d{1,4}\\s*页(?:\\s*/\\s*共?\\s*\\d{1,4}\\s*页)?|page\\s*\\d{1,4}(?:\\s*(?:/|of)\\s*\\d{1,4})?|\\d{1,4}\\s*/\\s*\\d{1,4})$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** 用于归一化页眉/页脚中动态变化数字（如页码）的正则 */
    private static final Pattern DIGIT_RUN_PATTERN = Pattern.compile("\\d+");
    /** 匹配数据库存储非法控制字符（保留 Tab、LF、CR，剥离 NUL 等控制符） */
    private static final Pattern ILLEGAL_CONTROL_CHARS = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

    @Override
    public String code() {
        return RagConstants.PARSER_LOCAL_STRUCTURED;
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public boolean supports(String fileType, ParseMode mode) {
        // 作为兜底和标准解析器支持全部常规文本及办公文档格式
        return true;
    }

    @Override
    public ParsedDocument parse(ParseInput input) throws IOException {
        String fileName = input.fileName() != null ? input.fileName() : "untitled.txt";
        String fileType = input.fileType() != null ? input.fileType().toLowerCase(Locale.ROOT) : "txt";
        KbIngestionConfig cfg = input.ingestionConfig() != null ? input.ingestionConfig() : KbIngestionConfig.defaults();
        byte[] bytes = input.bytes() != null ? input.bytes() : new byte[0];

        return switch (fileType) {
            case "pdf" -> parsePdf(fileName, fileType, bytes, cfg);
            case "docx" -> parseDocx(fileName, fileType, bytes);
            case "xlsx" -> parseXlsx(fileName, fileType, bytes, cfg);
            case "pptx" -> parsePptx(fileName, fileType, bytes);
            case "html", "htm" -> parseHtml(fileName, fileType, bytes);
            case "md", "markdown" -> parseMarkdown(fileName, fileType, new String(bytes, StandardCharsets.UTF_8));
            default -> parsePlainText(fileName, fileType, new String(bytes, StandardCharsets.UTF_8));
        };
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                "PARSER",
                code(),
                "标准结构化文档解析",
                "内置多格式结构化解析引擎，保留章节层级、表格表头、代码块与页码定位，自动清洗重复页眉页脚",
                true,
                Map.of("supportedModes", List.of(ParseMode.STANDARD.name(), ParseMode.AUTO.name()),
                        "formats", List.of("pdf", "docx", "xlsx", "pptx", "md", "html", "txt"))
        );
    }

    /**
     * 逐页解析 PDF 并可选剔除高频重复页眉、页脚与页码噪声。
     */
    private ParsedDocument parsePdf(String fileName, String fileType, byte[] bytes, KbIngestionConfig cfg) throws IOException {
        List<List<String>> pageLinesList = new ArrayList<>();
        int totalPages;
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            totalPages = doc.getNumberOfPages();
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            for (int page = 1; page <= totalPages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = normalizeLineBreaks(stripper.getText(doc));
                List<String> lines = new ArrayList<>();
                for (String line : pageText.split("\n", -1)) {
                    lines.add(line.stripTrailing());
                }
                pageLinesList.add(lines);
            }
        }

        Set<String> noiseLines = (cfg.pdfHeaderFooterStripped() && totalPages >= RagConstants.PDF_HEADER_FOOTER_MIN_PAGES)
                ? detectRepeatedHeaderFooterLines(pageLinesList, totalPages)
                : Set.of();

        List<DocumentBlock> blocks = new ArrayList<>();
        int order = 0;
        for (int idx = 0; idx < pageLinesList.size(); idx++) {
            int pageNo = idx + 1;
            String cleanedPage = cleanPdfPageLines(pageLinesList.get(idx), noiseLines, cfg.pdfHeaderFooterStripped());
            if (cleanedPage.isBlank()) {
                continue;
            }
            for (String para : cleanedPage.split("\n\n")) {
                String trimmed = para.trim();
                if (!trimmed.isEmpty()) {
                    blocks.add(new DocumentBlock(
                            order++, BlockType.PARAGRAPH, 0, List.of(), pageNo, trimmed, List.of(), Map.of()
                    ));
                }
            }
        }
        return new ParsedDocument(fileName, fileType, code(), totalPages,
                Map.of("strippedNoisePatterns", noiseLines.size()), blocks);
    }

    /**
     * 统计 PDF 每页首尾若干短行出现频次，识别高频重复页眉与页脚。
     */
    private Set<String> detectRepeatedHeaderFooterLines(List<List<String>> pages, int totalPages) {
        Map<String, Integer> freq = new HashMap<>();
        for (List<String> lines : pages) {
            List<String> nonBlank = lines.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
            if (nonBlank.isEmpty()) {
                continue;
            }
            Set<String> seenOnPage = new HashSet<>();
            int headCount = Math.min(2, nonBlank.size());
            for (int i = 0; i < headCount; i++) {
                collectHeaderFooterCandidate(nonBlank.get(i), seenOnPage);
            }
            int tailStart = Math.max(headCount, nonBlank.size() - 2);
            for (int i = tailStart; i < nonBlank.size(); i++) {
                collectHeaderFooterCandidate(nonBlank.get(i), seenOnPage);
            }
            for (String candidate : seenOnPage) {
                freq.merge(candidate, 1, Integer::sum);
            }
        }
        int minCount = (int) Math.ceil(totalPages * RagConstants.PDF_HEADER_FOOTER_FREQ_THRESHOLD);
        Set<String> result = new HashSet<>();
        for (Map.Entry<String, Integer> entry : freq.entrySet()) {
            if (entry.getValue() >= minCount) {
                result.add(entry.getKey());
            }
        }
        return result;
    }

    /** 收集长度受控的页眉/页脚候选文本行（将动态数字归一化为模板以便识别带页码的重复页眉）。 */
    private void collectHeaderFooterCandidate(String line, Set<String> seenOnPage) {
        if (line.length() <= RagConstants.PDF_HEADER_FOOTER_MAX_LINE_LEN) {
            seenOnPage.add(normalizeHeaderFooterPattern(line));
        }
    }

    /** 将页眉/页脚中的连续数字归一化为占位符 {@code #}，以匹配包含递增页码的重复页眉。 */
    private String normalizeHeaderFooterPattern(String line) {
        return DIGIT_RUN_PATTERN.matcher(line.trim()).replaceAll("#");
    }

    /** 清洗单页 PDF 文本行，移除命中的高频页眉页脚与孤立页码行。 */
    private String cleanPdfPageLines(List<String> lines, Set<String> noiseLines, boolean stripNoise) {
        StringBuilder sb = new StringBuilder();
        int consecutiveBlank = 0;
        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) {
                consecutiveBlank++;
                if (consecutiveBlank <= 1 && !sb.isEmpty()) {
                    sb.append('\n');
                }
                continue;
            }
            if (stripNoise && (noiseLines.contains(normalizeHeaderFooterPattern(trimmed))
                    || PAGE_NO_NOISE_PATTERN.matcher(trimmed).matches())) {
                continue;
            }
            consecutiveBlank = 0;
            if (!sb.isEmpty() && sb.charAt(sb.length() - 1) != '\n') {
                sb.append('\n');
            }
            sb.append(trimmed).append('\n');
        }
        return sb.toString().trim();
    }

    /**
     * 按原文档 BodyElement 真实顺序解析 Word (.docx)，保留标题层级与表格原位。
     */
    private ParsedDocument parseDocx(String fileName, String fileType, byte[] bytes) throws IOException {
        List<DocumentBlock> blocks = new ArrayList<>();
        Deque<HeadingEntry> headingStack = new ArrayDeque<>();
        int order = 0;
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            for (IBodyElement element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String text = paragraph.getText() != null ? paragraph.getText().trim() : "";
                    if (text.isEmpty()) {
                        continue;
                    }
                    int headingLevel = detectWordHeadingLevel(paragraph);
                    if (headingLevel > 0) {
                        pushHeading(headingStack, headingLevel, text);
                        blocks.add(new DocumentBlock(
                                order++, BlockType.HEADING, headingLevel, snapshotPath(headingStack),
                                null, "#".repeat(headingLevel) + " " + text, List.of(), Map.of()
                        ));
                    } else {
                        blocks.add(DocumentBlock.ofText(order++, BlockType.PARAGRAPH, snapshotPath(headingStack), text));
                    }
                } else if (element instanceof XWPFTable table) {
                    TableExtraction extracted = extractWordTable(table);
                    if (!extracted.markdown().isBlank()) {
                        blocks.add(new DocumentBlock(
                                order++, BlockType.TABLE, 0, snapshotPath(headingStack),
                                null, extracted.markdown(), extracted.headers(), Map.of()
                        ));
                    }
                }
            }
        }
        return new ParsedDocument(fileName, fileType, code(), 0, Map.of(), blocks);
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
    private TableExtraction extractWordTable(XWPFTable table) {
        List<List<String>> rows = new ArrayList<>();
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            boolean hasText = false;
            for (XWPFTableCell cell : row.getTableCells()) {
                String val = sanitizeTableCell(cell.getText());
                if (!val.isEmpty()) {
                    hasText = true;
                }
                cells.add(val);
            }
            if (hasText) {
                rows.add(cells);
            }
        }
        return buildMarkdownTable(rows);
    }

    /**
     * 解析 Excel (.xlsx) 各工作表，自动识别表头并按行组生成带表头复写的 Markdown 表格块。
     */
    private ParsedDocument parseXlsx(String fileName, String fileType, byte[] bytes, KbIngestionConfig cfg) throws IOException {
        List<DocumentBlock> blocks = new ArrayList<>();
        DataFormatter formatter = new DataFormatter();
        int order = 0;
        int sheetCount;
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            sheetCount = workbook.getNumberOfSheets();
            for (int s = 0; s < sheetCount; s++) {
                Sheet sheet = workbook.getSheetAt(s);
                String sheetName = sheet.getSheetName() != null ? sheet.getSheetName().trim() : ("Sheet" + (s + 1));
                List<String> path = List.of(sheetName);
                blocks.add(new DocumentBlock(
                        order++, BlockType.HEADING, 2, path, s + 1, "## " + sheetName, List.of(), Map.of("sheetName", sheetName)
                ));

                List<List<String>> allRows = new ArrayList<>();
                int maxCols = 0;
                for (Row row : sheet) {
                    int lastCellNum = Math.max(row.getLastCellNum(), 0);
                    List<String> values = new ArrayList<>(lastCellNum);
                    boolean hasValue = false;
                    for (int c = 0; c < lastCellNum; c++) {
                        Cell cell = row.getCell(c);
                        String val = cell != null ? sanitizeTableCell(formatter.formatCellValue(cell)) : "";
                        if (!val.isEmpty()) {
                            hasValue = true;
                        }
                        values.add(val);
                    }
                    if (hasValue) {
                        maxCols = Math.max(maxCols, values.size());
                        allRows.add(values);
                    }
                }
                if (allRows.isEmpty()) {
                    continue;
                }
                List<String> headers = normalizeRowWidth(allRows.getFirst(), maxCols);
                List<List<String>> dataRows = allRows.size() > 1 ? allRows.subList(1, allRows.size()) : List.of();
                if (dataRows.isEmpty()) {
                    TableExtraction single = buildMarkdownTable(List.of(headers));
                    blocks.add(new DocumentBlock(
                            order++, BlockType.TABLE, 0, path, s + 1, single.markdown(), headers, Map.of("sheetName", sheetName)
                    ));
                    continue;
                }

                int groupSize = RagConstants.MAX_TABLE_ROWS_PER_CHUNK;
                for (int start = 0; start < dataRows.size(); start += groupSize) {
                    int end = Math.min(dataRows.size(), start + groupSize);
                    List<List<String>> slice = new ArrayList<>();
                    if (cfg.tableHeaderPreserved() || start == 0) {
                        slice.add(headers);
                    }
                    for (int r = start; r < end; r++) {
                        slice.add(normalizeRowWidth(dataRows.get(r), maxCols));
                    }
                    TableExtraction tableExt = buildMarkdownTable(slice);
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("sheetName", sheetName);
                    extra.put("rowRange", (start + 2) + "-" + (end + 1));
                    blocks.add(new DocumentBlock(
                            order++, BlockType.TABLE, 0, path, s + 1, tableExt.markdown(), headers, extra
                    ));
                }
            }
        }
        return new ParsedDocument(fileName, fileType, code(), sheetCount, Map.of("sheetCount", sheetCount), blocks);
    }

    /**
     * 解析 PowerPoint (.pptx) 每页幻灯片的文本框与表格内容，保留页码与标题路径。
     */
    private ParsedDocument parsePptx(String fileName, String fileType, byte[] bytes) throws IOException {
        List<DocumentBlock> blocks = new ArrayList<>();
        int order = 0;
        int totalSlides;
        try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(bytes))) {
            List<XSLFSlide> slides = ppt.getSlides();
            totalSlides = slides.size();
            for (int i = 0; i < slides.size(); i++) {
                int slideNo = i + 1;
                XSLFSlide slide = slides.get(i);
                String slideLabel = "Slide " + slideNo;
                List<String> path = List.of(slideLabel);
                blocks.add(new DocumentBlock(
                        order++, BlockType.HEADING, 2, path, slideNo, "## " + slideLabel, List.of(), Map.of("slideNo", slideNo)
                ));
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape textShape) {
                        String text = textShape.getText() != null ? normalizeLineBreaks(textShape.getText()).trim() : "";
                        if (!text.isEmpty()) {
                            blocks.add(new DocumentBlock(
                                    order++, BlockType.PARAGRAPH, 0, path, slideNo, text, List.of(), Map.of("slideNo", slideNo)
                            ));
                        }
                    } else if (shape instanceof XSLFTable table) {
                        List<List<String>> rows = new ArrayList<>();
                        for (XSLFTableRow row : table.getRows()) {
                            List<String> cells = new ArrayList<>();
                            for (XSLFTableCell cell : row.getCells()) {
                                cells.add(sanitizeTableCell(cell.getText()));
                            }
                            if (cells.stream().anyMatch(c -> !c.isEmpty())) {
                                rows.add(cells);
                            }
                        }
                        TableExtraction ext = buildMarkdownTable(rows);
                        if (!ext.markdown().isBlank()) {
                            blocks.add(new DocumentBlock(
                                    order++, BlockType.TABLE, 0, path, slideNo, ext.markdown(), ext.headers(), Map.of("slideNo", slideNo)
                            ));
                        }
                    }
                }
            }
        }
        return new ParsedDocument(fileName, fileType, code(), totalSlides, Map.of("slideCount", totalSlides), blocks);
    }

    /**
     * 结构化解析 HTML 文档，保留标题层级、段落、列表、代码块与表格语义。
     */
    private ParsedDocument parseHtml(String fileName, String fileType, byte[] bytes) {
        String raw = new String(bytes, StandardCharsets.UTF_8);
        Document doc = Jsoup.parse(raw);
        doc.select("script, style, noscript, nav, footer").remove();
        List<DocumentBlock> blocks = new ArrayList<>();
        Deque<HeadingEntry> headingStack = new ArrayDeque<>();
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
                    pushHeading(headingStack, level, title);
                    blocks.add(new DocumentBlock(
                            order++, BlockType.HEADING, level, snapshotPath(headingStack),
                            null, "#".repeat(level) + " " + title, List.of(), Map.of()
                    ));
                }
            } else if ("table".equals(tag)) {
                TableExtraction ext = extractHtmlTable(el);
                if (!ext.markdown().isBlank()) {
                    blocks.add(new DocumentBlock(
                            order++, BlockType.TABLE, 0, snapshotPath(headingStack),
                            null, ext.markdown(), ext.headers(), Map.of()
                    ));
                }
            } else if ("pre".equals(tag)) {
                String codeText = el.text().trim();
                if (!codeText.isEmpty()) {
                    blocks.add(new DocumentBlock(
                            order++, BlockType.CODE, 0, snapshotPath(headingStack),
                            null, "```\n" + codeText + "\n```", List.of(), Map.of()
                    ));
                }
            } else if (el.closest("table") == null) {
                String text = el.text().trim();
                if (!text.isEmpty()) {
                    BlockType type = "li".equals(tag) ? BlockType.LIST : BlockType.PARAGRAPH;
                    blocks.add(DocumentBlock.ofText(order++, type, snapshotPath(headingStack), text));
                }
            }
        }
        if (blocks.isEmpty()) {
            String fallback = doc.text().trim();
            if (!fallback.isEmpty()) {
                blocks.add(DocumentBlock.ofText(0, BlockType.PARAGRAPH, List.of(), fallback));
            }
        }
        return new ParsedDocument(fileName, fileType, code(), 0, Map.of(), blocks);
    }

    /** 将 HTML 表格节点转换为 Markdown 表格结构。 */
    private TableExtraction extractHtmlTable(Element tableEl) {
        List<List<String>> rows = new ArrayList<>();
        for (Element tr : tableEl.select("tr")) {
            List<String> cells = new ArrayList<>();
            for (Element cell : tr.select("th, td")) {
                cells.add(sanitizeTableCell(cell.text()));
            }
            if (cells.stream().anyMatch(c -> !c.isEmpty())) {
                rows.add(cells);
            }
        }
        return buildMarkdownTable(rows);
    }

    /**
     * 结构化解析 Markdown 文档，识别标题树、原子代码块、表格块与正文段落。
     */
    private ParsedDocument parseMarkdown(String fileName, String fileType, String raw) {
        String normalized = normalizeLineBreaks(raw);
        String[] lines = normalized.split("\n", -1);
        List<DocumentBlock> blocks = new ArrayList<>();
        Deque<HeadingEntry> headingStack = new ArrayDeque<>();
        StringBuilder buffer = new StringBuilder();
        boolean inCodeFence = false;
        boolean inTable = false;
        int order = 0;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                if (!inCodeFence) {
                    order = flushMarkdownBuffer(blocks, buffer, inTable ? BlockType.TABLE : BlockType.PARAGRAPH, headingStack, order);
                    inTable = false;
                    inCodeFence = true;
                    buffer.append(line).append('\n');
                } else {
                    buffer.append(line);
                    blocks.add(new DocumentBlock(
                            order++, BlockType.CODE, 0, snapshotPath(headingStack),
                            null, buffer.toString().trim(), List.of(), Map.of()
                    ));
                    buffer.setLength(0);
                    inCodeFence = false;
                }
                continue;
            }
            if (inCodeFence) {
                buffer.append(line).append('\n');
                continue;
            }
            Matcher headingMatcher = MD_HEADING_PATTERN.matcher(trimmed);
            if (headingMatcher.matches()) {
                order = flushMarkdownBuffer(blocks, buffer, inTable ? BlockType.TABLE : BlockType.PARAGRAPH, headingStack, order);
                inTable = false;
                int level = headingMatcher.group(1).length();
                String title = headingMatcher.group(2).trim();
                pushHeading(headingStack, level, title);
                blocks.add(new DocumentBlock(
                        order++, BlockType.HEADING, level, snapshotPath(headingStack),
                        null, trimmed, List.of(), Map.of()
                ));
                continue;
            }
            boolean looksLikeTableLine = trimmed.startsWith("|") && trimmed.endsWith("|") && trimmed.length() > 2;
            if (looksLikeTableLine) {
                if (!inTable) {
                    order = flushMarkdownBuffer(blocks, buffer, BlockType.PARAGRAPH, headingStack, order);
                    inTable = true;
                }
                buffer.append(trimmed).append('\n');
                continue;
            }
            if (inTable) {
                order = flushMarkdownBuffer(blocks, buffer, BlockType.TABLE, headingStack, order);
                inTable = false;
            }
            if (trimmed.isEmpty()) {
                order = flushMarkdownBuffer(blocks, buffer, BlockType.PARAGRAPH, headingStack, order);
            } else {
                buffer.append(line.stripTrailing()).append('\n');
            }
        }
        BlockType tailType = inCodeFence ? BlockType.CODE : (inTable ? BlockType.TABLE : BlockType.PARAGRAPH);
        flushMarkdownBuffer(blocks, buffer, tailType, headingStack, order);
        return new ParsedDocument(fileName, fileType, code(), 0, Map.of(), blocks);
    }

    /** 将 Markdown 缓冲区内容落为对应类型的结构化块。 */
    private int flushMarkdownBuffer(List<DocumentBlock> blocks, StringBuilder buffer, BlockType type,
                                    Deque<HeadingEntry> headingStack, int order) {
        String content = buffer.toString().trim();
        buffer.setLength(0);
        if (content.isEmpty()) {
            return order;
        }
        List<String> headers = type == BlockType.TABLE ? extractMarkdownTableHeaders(content) : List.of();
        blocks.add(new DocumentBlock(
                order, type, 0, snapshotPath(headingStack), null, content, headers, Map.of()
        ));
        return order + 1;
    }

    /** 从 Markdown 表格文本的首行提取表头列列表。 */
    private List<String> extractMarkdownTableHeaders(String tableMarkdown) {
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
     * 解析纯文本、代码与配置类文件（按空行拆分为段落块）。
     */
    private ParsedDocument parsePlainText(String fileName, String fileType, String raw) {
        String normalized = normalizeLineBreaks(raw).trim();
        List<DocumentBlock> blocks = new ArrayList<>();
        if (!normalized.isEmpty()) {
            int order = 0;
            for (String para : normalized.split("\n{2,}")) {
                String trimmed = para.trim();
                if (!trimmed.isEmpty()) {
                    blocks.add(DocumentBlock.ofText(order++, BlockType.PARAGRAPH, List.of(), trimmed));
                }
            }
        }
        return new ParsedDocument(fileName, fileType, code(), 0, Map.of(), blocks);
    }

    /** 标题层级栈元素。 */
    private record HeadingEntry(int level, String title) {}

    /** 表格提取中间结果。 */
    private record TableExtraction(String markdown, List<String> headers) {}

    /** 更新章节标题面包屑栈。 */
    private void pushHeading(Deque<HeadingEntry> stack, int level, String title) {
        while (!stack.isEmpty() && stack.peekLast().level() >= level) {
            stack.pollLast();
        }
        stack.addLast(new HeadingEntry(level, title));
    }

    /** 快照当前章节标题路径列表。 */
    private List<String> snapshotPath(Deque<HeadingEntry> stack) {
        if (stack.isEmpty()) {
            return List.of();
        }
        return stack.stream().map(HeadingEntry::title).toList();
    }

    /** 将二维单元格列表构建为标准 Markdown 表格并提取表头。 */
    private TableExtraction buildMarkdownTable(List<List<String>> rows) {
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
    private List<String> normalizeRowWidth(List<String> row, int colCount) {
        List<String> out = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            out.add(i < row.size() ? row.get(i) : "");
        }
        return out;
    }

    /** 清洗单元格文本中的换行与竖线，避免破坏 Markdown 表格结构。 */
    private String sanitizeTableCell(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\r\n", " ").replace("\n", " ").replace("\r", " ")
                .replace("|", "\\|").trim();
    }

    /** 清洗非法控制字符（含 UTF-8 禁用的 NUL 字节）并统一文本换行符为 {@code \n}。 */
    private String normalizeLineBreaks(String input) {
        if (input == null) {
            return "";
        }
        String sanitized = ILLEGAL_CONTROL_CHARS.matcher(input).replaceAll("");
        return sanitized.replace("\r\n", "\n").replace("\r", "\n");
    }
}
