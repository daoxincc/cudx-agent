package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PDF 文档格式解析器。
 * <p>
 * 支持矢量框线/合并单元格/三线表结构化提取（按真实阅读顺序与正文交错输出 {@link BlockType#TABLE}）、
 * 基于坐标的自适应单/双栏版面重排、全页及奇偶页交替页眉/页脚模板识别清洗与孤立页码过滤。
 */
@Component
public class PdfFormatParser implements FormatDocumentParser {

    private static final Pattern PAGE_NO_NOISE_PATTERN = Pattern.compile(
            "^(?:[-—–\\s]{0,4}\\d{1,4}[-—–\\s]{0,4}|第\\s{0,2}\\d{1,4}\\s{0,2}页(?:\\s{0,2}/\\s{0,2}共?\\s{0,2}\\d{1,4}\\s{0,2}页)?|page\\s{0,2}\\d{1,4}(?:\\s{0,2}(?:/|of)\\s{0,2}\\d{1,4})?|\\d{1,4}\\s{0,2}/\\s{0,2}\\d{1,4})$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** 用于归一化页眉/页脚中动态变化数字（如递增页码）的正则 */
    private static final Pattern DIGIT_RUN_PATTERN = Pattern.compile("\\d+");

    /** 单页中间提取快照（供本地全页解析与多模态混合解析器共享）。 */
    public record RawPageSnapshot(
            int pageNo,
            List<PageBand> bands,
            List<String> nonTableLines,
            boolean twoColumnDetected,
            int tableCount,
            int rawTextLength,
            PdfPageLayoutAnalyzer.PageVisualAnalysis visualAnalysis
    ) {}

    /** 页面按自上而下阅读顺序排列的局部带（普通正文区间或结构化表格区间）。 */
    public record PageBand(
            boolean isTable,
            List<String> textLines,
            StructuredParserSupport.TableExtraction tableExtraction
    ) {}

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of("pdf");
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) throws IOException {
        KbIngestionConfig cfg = ctx.ingestionConfig();
        List<RawPageSnapshot> snapshots = new ArrayList<>();
        int totalPages;
        int twoColumnPages = 0;
        int tablesExtracted = 0;

        try (PDDocument doc = Loader.loadPDF(ctx.bytes())) {
            totalPages = doc.getNumberOfPages();
            for (int page = 1; page <= totalPages; page++) {
                RawPageSnapshot snapshot = extractRawPage(doc, page);
                snapshots.add(snapshot);
                if (snapshot.twoColumnDetected()) {
                    twoColumnPages++;
                }
                tablesExtracted += snapshot.tableCount();
            }
        }

        Set<String> noiseLines = detectNoiseLines(snapshots, cfg.pdfHeaderFooterStripped());
        List<DocumentBlock> blocks = new ArrayList<>();
        int order = 0;
        for (RawPageSnapshot snapshot : snapshots) {
            List<DocumentBlock> pageBlocks = materializePageBlocks(snapshot, noiseLines, cfg.pdfHeaderFooterStripped(), order);
            blocks.addAll(pageBlocks);
            order += pageBlocks.size();
        }
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), totalPages,
                Map.of(
                        "strippedNoisePatterns", noiseLines.size(),
                        "twoColumnPages", twoColumnPages,
                        "tablesExtracted", tablesExtracted
                ), blocks);
    }

    /**
     * 对已打开 PDF 文档的指定页执行矢量框线扫描、结构化表格提取与正文分栏重排。
     *
     * @param doc    已加载的 PDF 文档
     * @param pageNo 目标页码（1-based）
     * @return 单页中间提取快照
     * @throws IOException PDF 页面解析异常
     */
    public RawPageSnapshot extractRawPage(PDDocument doc, int pageNo) throws IOException {
        PDPage pdPage = doc.getPage(pageNo - 1);
        PdfPageLayoutAnalyzer.PageVisualAnalysis visualAnalysis = PdfPageLayoutAnalyzer.analyze(pdPage);
        ColumnAwarePdfTextExtractor.PageCharCollection charCollection = ColumnAwarePdfTextExtractor.collectPagePositions(doc, pageNo);

        List<TextPosition> allPositions = charCollection.positions();
        float pageWidth = charCollection.pageWidth();
        List<PdfTableExtractor.TableRegion> tables = PdfTableExtractor.extractTables(allPositions, visualAnalysis);

        List<PageBand> bands = new ArrayList<>();
        List<String> allNonTableLines = new ArrayList<>();
        boolean twoColumnDetected = false;

        if (tables.isEmpty()) {
            ColumnAwarePdfTextExtractor.PageExtraction extraction =
                    ColumnAwarePdfTextExtractor.extractFromPositions(allPositions, pageWidth, charCollection.defaultText());
            twoColumnDetected = extraction.twoColumnDetected();
            List<String> lines = splitNormalizedLines(extraction.text());
            allNonTableLines.addAll(lines);
            bands.add(new PageBand(false, lines, null));
        } else {
            List<PdfTableExtractor.RectBox> tableBoxes = tables.stream()
                    .map(PdfTableExtractor.TableRegion::bounds)
                    .toList();
            List<TextPosition> bodyPositions = PdfTableExtractor.filterOutsideRegions(allPositions, tableBoxes);

            float prevY = -Float.MAX_VALUE;
            for (PdfTableExtractor.TableRegion table : tables) {
                float bandBottom = table.bounds().y1();
                List<TextPosition> segChars = filterPositionsByYBand(bodyPositions, prevY, bandBottom);
                if (!segChars.isEmpty()) {
                    ColumnAwarePdfTextExtractor.PageExtraction segExt =
                            ColumnAwarePdfTextExtractor.extractFromPositions(segChars, pageWidth, null);
                    twoColumnDetected = twoColumnDetected || segExt.twoColumnDetected();
                    List<String> lines = splitNormalizedLines(segExt.text());
                    allNonTableLines.addAll(lines);
                    bands.add(new PageBand(false, lines, null));
                }
                bands.add(new PageBand(true, List.of(), table.extraction()));
                prevY = table.bounds().y2();
            }
            List<TextPosition> tailChars = filterPositionsByYBand(bodyPositions, prevY, Float.MAX_VALUE);
            if (!tailChars.isEmpty()) {
                ColumnAwarePdfTextExtractor.PageExtraction tailExt =
                        ColumnAwarePdfTextExtractor.extractFromPositions(tailChars, pageWidth, null);
                twoColumnDetected = twoColumnDetected || tailExt.twoColumnDetected();
                List<String> lines = splitNormalizedLines(tailExt.text());
                allNonTableLines.addAll(lines);
                bands.add(new PageBand(false, lines, null));
            }
        }

        int rawTextLen = charCollection.defaultText() != null ? charCollection.defaultText().trim().length() : 0;
        return new RawPageSnapshot(pageNo, bands, allNonTableLines, twoColumnDetected, tables.size(), rawTextLen, visualAnalysis);
    }

    /**
     * 统计全文档各页首尾重复页眉/页脚模板。
     *
     * @param snapshots   各页原始提取快照
     * @param stripNoise  是否开启页眉页脚去噪
     * @return 待清洗的归一化页眉/页脚模板集合
     */
    public Set<String> detectNoiseLines(List<RawPageSnapshot> snapshots, boolean stripNoise) {
        if (!stripNoise || snapshots.size() < RagConstants.PDF_HEADER_FOOTER_MIN_PAGES) {
            return Set.of();
        }
        List<List<String>> pageLines = snapshots.stream().map(RawPageSnapshot::nonTableLines).toList();
        return detectRepeatedHeaderFooterLines(pageLines, snapshots.size());
    }

    /**
     * 将单页原始快照物化为按阅读顺序排列的 {@link DocumentBlock} 列表（含正文段落与结构化表格）。
     *
     * @param snapshot   单页快照
     * @param noiseLines 待过滤的页眉/页脚模板集合
     * @param stripNoise 是否开启去噪
     * @param startOrder 起始块序号
     * @return 物化后的语义块列表
     */
    public List<DocumentBlock> materializePageBlocks(RawPageSnapshot snapshot,
                                                     Set<String> noiseLines,
                                                     boolean stripNoise,
                                                     int startOrder) {
        List<DocumentBlock> out = new ArrayList<>();
        int order = startOrder;
        for (PageBand band : snapshot.bands()) {
            if (band.isTable() && band.tableExtraction() != null) {
                StructuredParserSupport.TableExtraction te = band.tableExtraction();
                if (!te.markdown().isBlank()) {
                    Map<String, Object> meta = te.hasMergedCells()
                            ? Map.of("hasMergedCells", true, "source", "pdf_table")
                            : Map.of("source", "pdf_table");
                    out.add(new DocumentBlock(
                            order++, BlockType.TABLE, 0, List.of(), snapshot.pageNo(),
                            te.markdown(), te.headers(), meta
                    ));
                }
                continue;
            }
            String cleaned = cleanPdfPageLines(band.textLines(), noiseLines, stripNoise);
            if (cleaned.isBlank()) {
                continue;
            }
            for (String para : cleaned.split("\n\n")) {
                String trimmed = para.trim();
                if (!trimmed.isEmpty()) {
                    out.add(new DocumentBlock(
                            order++, BlockType.PARAGRAPH, 0, List.of(), snapshot.pageNo(),
                            trimmed, List.of(), Map.of()
                    ));
                }
            }
        }
        return out;
    }

    /**
     * 过滤落在指定垂直区间 (topY, bottomY] 内的字符位置列表。
     *
     * @param positions 待过滤的字符位置列表
     * @param topY      垂直区间上边界（开区间，pt）
     * @param bottomY   垂直区间下边界（闭区间，pt）
     * @return 落在目标垂直区间内的字符位置子集
     */
    private List<TextPosition> filterPositionsByYBand(List<TextPosition> positions, float topY, float bottomY) {
        List<TextPosition> out = new ArrayList<>();
        for (TextPosition p : positions) {
            float cy = p.getYDirAdj() - p.getHeightDir() * 0.35f;
            if (cy > topY && cy <= bottomY) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * 归一化换行符并按行切分（保留空行以维持段落边界）。
     *
     * @param rawText 原始提取文本
     * @return 去除行尾空白后的文本行列表
     */
    private List<String> splitNormalizedLines(String rawText) {
        String normalized = StructuredParserSupport.normalizeLineBreaks(rawText);
        List<String> lines = new ArrayList<>();
        for (String line : normalized.split("\n", -1)) {
            lines.add(line.stripTrailing());
        }
        return lines;
    }

    /**
     * 统计 PDF 每页首尾短行出现频次，识别全页高频及奇偶页交替重复页眉与页脚。
     *
     * @param pages      各页非表格文本行列表
     * @param totalPages PDF 文档总页数
     * @return 命中的归一化页眉/页脚噪声模板集合
     */
    private Set<String> detectRepeatedHeaderFooterLines(List<List<String>> pages, int totalPages) {
        Map<String, Integer> allFreq = new HashMap<>();
        Map<String, Integer> oddFreq = new HashMap<>();
        Map<String, Integer> evenFreq = new HashMap<>();
        int oddPages = 0;
        int evenPages = 0;

        for (int idx = 0; idx < pages.size(); idx++) {
            boolean isOddPage = (idx % 2 == 0);
            if (isOddPage) {
                oddPages++;
            } else {
                evenPages++;
            }
            List<String> nonBlank = pages.get(idx).stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
            if (nonBlank.isEmpty()) {
                continue;
            }
            Set<String> seenOnPage = new HashSet<>();
            int edgeWindow = nonBlank.size() >= 4 ? 2 : 1;
            int headCount = Math.min(edgeWindow, nonBlank.size());
            for (int i = 0; i < headCount; i++) {
                collectHeaderFooterCandidate(nonBlank.get(i), seenOnPage);
            }
            if (nonBlank.size() >= 3) {
                int tailStart = Math.max(headCount, nonBlank.size() - edgeWindow);
                for (int i = tailStart; i < nonBlank.size(); i++) {
                    collectHeaderFooterCandidate(nonBlank.get(i), seenOnPage);
                }
            }
            Map<String, Integer> parityFreq = isOddPage ? oddFreq : evenFreq;
            for (String candidate : seenOnPage) {
                allFreq.merge(candidate, 1, Integer::sum);
                parityFreq.merge(candidate, 1, Integer::sum);
            }
        }

        Set<String> result = new HashSet<>();
        int allMinCount = (int) Math.ceil(totalPages * RagConstants.PDF_HEADER_FOOTER_FREQ_THRESHOLD);
        collectFrequentPatterns(allFreq, allMinCount, result);

        if (totalPages >= RagConstants.PDF_ALTERNATING_HEADER_MIN_PAGES) {
            int oddMinCount = Math.max(RagConstants.PDF_ALTERNATING_HEADER_MIN_GROUP_HITS,
                    (int) Math.ceil(oddPages * RagConstants.PDF_HEADER_FOOTER_FREQ_THRESHOLD));
            int evenMinCount = Math.max(RagConstants.PDF_ALTERNATING_HEADER_MIN_GROUP_HITS,
                    (int) Math.ceil(evenPages * RagConstants.PDF_HEADER_FOOTER_FREQ_THRESHOLD));
            collectFrequentPatterns(oddFreq, oddMinCount, result);
            collectFrequentPatterns(evenFreq, evenMinCount, result);
        }
        return result;
    }

    /**
     * 将出现频次达到阈值的页眉/页脚模板加入清洗集合。
     *
     * @param freq     模板出现频次统计映射
     * @param minCount 判定为高频噪声的最小命中页数阈值
     * @param target   目标清洗模板集合
     */
    private void collectFrequentPatterns(Map<String, Integer> freq, int minCount, Set<String> target) {
        for (Map.Entry<String, Integer> entry : freq.entrySet()) {
            if (entry.getValue() >= minCount) {
                target.add(entry.getKey());
            }
        }
    }

    /**
     * 收集长度受控的页眉/页脚候选文本行。
     *
     * @param line       单页首尾区域的非空文本行
     * @param seenOnPage 当前页已收集的归一化候选模板集合
     */
    private void collectHeaderFooterCandidate(String line, Set<String> seenOnPage) {
        if (line.length() <= RagConstants.PDF_HEADER_FOOTER_MAX_LINE_LEN) {
            seenOnPage.add(normalizeHeaderFooterPattern(line));
        }
    }

    /**
     * 将页眉/页脚中的连续数字归一化为占位符 {@code #}，以匹配递增页码模板。
     *
     * @param line 原始页眉或页脚文本行
     * @return 数字归一化后的模板字符串
     */
    private String normalizeHeaderFooterPattern(String line) {
        return DIGIT_RUN_PATTERN.matcher(line.trim()).replaceAll("#");
    }

    /**
     * 清洗单页 PDF 文本行，移除命中的高频页眉页脚与孤立页码行。
     *
     * @param lines      单页原始文本行列表
     * @param noiseLines 待过滤的归一化页眉/页脚模板集合
     * @param stripNoise 是否开启页眉页脚与页码清洗
     * @return 清洗并折叠多余空行后的页面正文
     */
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
}
