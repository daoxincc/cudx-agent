package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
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
 * 支持基于坐标的自适应单/双栏版面重排、全页及奇偶页交替页眉/页脚模板识别清洗与孤立页码过滤。
 */
@Component
public class PdfFormatParser implements FormatDocumentParser {

    private static final Pattern PAGE_NO_NOISE_PATTERN = Pattern.compile(
            "^(?:[-—–\\s]{0,4}\\d{1,4}[-—–\\s]{0,4}|第\\s{0,2}\\d{1,4}\\s{0,2}页(?:\\s{0,2}/\\s{0,2}共?\\s{0,2}\\d{1,4}\\s{0,2}页)?|page\\s{0,2}\\d{1,4}(?:\\s{0,2}(?:/|of)\\s{0,2}\\d{1,4})?|\\d{1,4}\\s{0,2}/\\s{0,2}\\d{1,4})$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** 用于归一化页眉/页脚中动态变化数字（如递增页码）的正则 */
    private static final Pattern DIGIT_RUN_PATTERN = Pattern.compile("\\d+");

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of("pdf");
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) throws IOException {
        KbIngestionConfig cfg = ctx.ingestionConfig();
        List<List<String>> pageLinesList = new ArrayList<>();
        int totalPages;
        int twoColumnPages = 0;

        try (PDDocument doc = Loader.loadPDF(ctx.bytes())) {
            totalPages = doc.getNumberOfPages();
            for (int page = 1; page <= totalPages; page++) {
                ColumnAwarePdfTextExtractor.PageExtraction extraction = ColumnAwarePdfTextExtractor.extractPage(doc, page);
                if (extraction.twoColumnDetected()) {
                    twoColumnPages++;
                }
                String pageText = StructuredParserSupport.normalizeLineBreaks(extraction.text());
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
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), totalPages,
                Map.of("strippedNoisePatterns", noiseLines.size(), "twoColumnPages", twoColumnPages), blocks);
    }

    /** 统计 PDF 每页首尾短行出现频次，识别全页高频及奇偶页交替重复页眉与页脚。 */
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

    /** 将出现频次达到阈值的页眉/页脚模板加入清洗集合。 */
    private void collectFrequentPatterns(Map<String, Integer> freq, int minCount, Set<String> target) {
        for (Map.Entry<String, Integer> entry : freq.entrySet()) {
            if (entry.getValue() >= minCount) {
                target.add(entry.getKey());
            }
        }
    }

    /** 收集长度受控的页眉/页脚候选文本行。 */
    private void collectHeaderFooterCandidate(String line, Set<String> seenOnPage) {
        if (line.length() <= RagConstants.PDF_HEADER_FOOTER_MAX_LINE_LEN) {
            seenOnPage.add(normalizeHeaderFooterPattern(line));
        }
    }

    /** 将页眉/页脚中的连续数字归一化为占位符 {@code #}，以匹配递增页码模板。 */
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
}
