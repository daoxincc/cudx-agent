package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.constant.RagConstants;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 版面感知 PDF 文本提取器（自适应单栏 / 双栏重排）。
 * <p>
 * 针对学术论文、期刊简报等双栏排版 PDF，通过字符坐标聚类与页面中部垂直空白沟（Gutter）检测，
 * 自动识别双栏区域并按「顶部通栏 → 左栏自上而下 → 右栏自上而下 → 底部通栏」的真实阅读顺序重排；
 * 对单栏页或宽表页自动回退为标准顺序提取，避免误拆。
 */
final class ColumnAwarePdfTextExtractor {

    private static final float MIN_LINE_Y_TOLERANCE = 2.5f;
    private static final float LINE_Y_HEIGHT_RATIO = 0.45f;
    private static final float SEGMENT_GAP_PAGE_RATIO = 0.018f;
    private static final float SEGMENT_GAP_CHAR_MULTIPLIER = 2.2f;
    private static final float GUTTER_SCAN_STEP_RATIO = 0.01f;
    private static final float SPLIT_TOLERANCE_PT = 2.0f;
    private static final float PARAGRAPH_GAP_MULTIPLIER = 1.65f;
    /** 双栏正文单段平均最小字符数（低于此值多为紧凑键值表，不触发双栏重排） */
    private static final double MIN_TWO_COLUMN_AVG_SEGMENT_CHARS = 14.0;

    /** 单页提取结果（含是否检测到双栏版面标记）。 */
    record PageExtraction(String text, boolean twoColumnDetected) {}

    /** 单页原始字符采集结果。 */
    record PageCharCollection(List<TextPosition> positions, String defaultText, float pageWidth) {}

    /** 单个视觉水平文本段（包含左右边界、基线 Y 坐标与文本）。 */
    private record TextSegment(float x, float endX, float y, float height, String text) {}

    /** 候选分割线评估结果。 */
    private record GutterCandidate(float splitX, int leftCount, int rightCount, int crossCount, float gapWidth) {}

    /** 双栏垂直区块范围与中轴配置。 */
    private record ColumnBand(float top, float bottom, float splitX) {}

    /** 禁止外部实例化 PDF 分栏文本提取工具类。 */
    private ColumnAwarePdfTextExtractor() {
    }

    /**
     * 采集指定页码（1-based）的全部字符位置坐标、默认顺序文本与页面宽度。
     *
     * @param doc    已加载的 PDF 文档
     * @param pageNo 目标页码（从 1 开始）
     * @return 单页字符采集结果
     * @throws IOException PDF 页面解析异常
     */
    static PageCharCollection collectPagePositions(PDDocument doc, int pageNo) throws IOException {
        PositionCollectorStripper collector = new PositionCollectorStripper();
        collector.setSortByPosition(true);
        collector.setStartPage(pageNo);
        collector.setEndPage(pageNo);
        StringWriter fallbackWriter = new StringWriter();
        collector.writeText(doc, fallbackWriter);

        PDPage page = doc.getPage(pageNo - 1);
        PDRectangle box = page.getCropBox() != null ? page.getCropBox() : page.getMediaBox();
        float pageWidth = box != null ? box.getWidth() : 0f;
        return new PageCharCollection(List.copyOf(collector.positions), fallbackWriter.toString(), pageWidth);
    }

    /**
     * 提取指定页码（1-based）的文本内容，自动识别双栏并按栏重排。
     *
     * @param doc    已加载的 PDF 文档
     * @param pageNo 目标页码（从 1 开始）
     * @return 提取后的页面文本与双栏检测标记
     * @throws IOException PDF 页面解析异常
     */
    static PageExtraction extractPage(PDDocument doc, int pageNo) throws IOException {
        PageCharCollection collection = collectPagePositions(doc, pageNo);
        if (collection.pageWidth() <= 0f || collection.positions().isEmpty()) {
            return new PageExtraction(collection.defaultText(), false);
        }
        return extractFromPositions(collection.positions(), collection.pageWidth(), collection.defaultText());
    }

    /**
     * 基于给定的字符位置子集（如已排除表格区域后的正文字符）执行自适应单/双栏提取。
     *
     * @param positions    目标字符位置列表
     * @param pageWidth    页面宽度（pt）
     * @param fallbackText 可选的默认顺序回退文本（为空时按视觉行重建单栏正文）
     * @return 提取后的文本与双栏检测标记
     */
    static PageExtraction extractFromPositions(List<TextPosition> positions, float pageWidth, String fallbackText) {
        if (positions == null || positions.isEmpty()) {
            return new PageExtraction("", false);
        }
        if (pageWidth <= 0f) {
            return new PageExtraction(fallbackText != null ? fallbackText : "", false);
        }
        List<TextSegment> segments = buildHorizontalSegments(positions, pageWidth);
        GutterCandidate bestGutter = detectTwoColumnGutter(segments, pageWidth);
        if (bestGutter == null) {
            if (fallbackText != null) {
                return new PageExtraction(fallbackText, false);
            }
            return new PageExtraction(renderSingleColumnSegments(segments), false);
        }
        String reordered = reorderTwoColumnSegments(segments, bestGutter.splitX());
        return new PageExtraction(reordered, true);
    }

    /**
     * 将文本段按单栏自上而下阅读顺序拼接（用于局部正文区间回退渲染）。
     *
     * @param segments 待拼接的水平文本段列表
     * @return 按单栏顺序拼接后的纯文本
     */
    private static String renderSingleColumnSegments(List<TextSegment> segments) {
        if (segments.isEmpty()) {
            return "";
        }
        List<TextSegment> sorted = new ArrayList<>(segments);
        sorted.sort(Comparator.comparingDouble(TextSegment::y).thenComparingDouble(TextSegment::x));
        StringBuilder out = new StringBuilder();
        float prevY = -1f;
        float prevHeight = 10f;
        for (TextSegment seg : sorted) {
            if (prevY >= 0f) {
                float dy = seg.y() - prevY;
                float sameLineTol = Math.max(MIN_LINE_Y_TOLERANCE, prevHeight * LINE_Y_HEIGHT_RATIO);
                if (dy <= sameLineTol) {
                    if (!out.isEmpty() && out.charAt(out.length() - 1) == '\n') {
                        out.setCharAt(out.length() - 1, ' ');
                    }
                    out.append(seg.text().trim()).append('\n');
                    continue;
                }
                if (dy > prevHeight * PARAGRAPH_GAP_MULTIPLIER) {
                    out.append('\n');
                }
            }
            appendLine(out, seg.text());
            prevY = seg.y();
            prevHeight = seg.height();
        }
        return out.toString().trim();
    }

    /**
     * 将字符坐标按视觉行聚类，并在明显水平空白处拆分为独立文本段。
     *
     * @param rawPositions 原始字符位置列表
     * @param pageWidth    页面宽度（pt）
     * @return 聚类切分后的水平文本段列表
     */
    private static List<TextSegment> buildHorizontalSegments(List<TextPosition> rawPositions, float pageWidth) {
        List<TextPosition> sorted = new ArrayList<>(rawPositions);
        sorted.sort(Comparator.comparingDouble(TextPosition::getYDirAdj)
                .thenComparingDouble(TextPosition::getXDirAdj));

        List<List<TextPosition>> visualLines = new ArrayList<>();
        for (TextPosition pos : sorted) {
            if (visualLines.isEmpty()) {
                List<TextPosition> first = new ArrayList<>();
                first.add(pos);
                visualLines.add(first);
                continue;
            }
            List<TextPosition> currentLine = visualLines.getLast();
            TextPosition anchor = currentLine.getFirst();
            float yTol = Math.max(MIN_LINE_Y_TOLERANCE, anchor.getHeightDir() * LINE_Y_HEIGHT_RATIO);
            if (Math.abs(pos.getYDirAdj() - anchor.getYDirAdj()) <= yTol) {
                currentLine.add(pos);
            } else {
                List<TextPosition> next = new ArrayList<>();
                next.add(pos);
                visualLines.add(next);
            }
        }

        List<TextSegment> segments = new ArrayList<>();
        float minGapByPage = pageWidth * SEGMENT_GAP_PAGE_RATIO;
        for (List<TextPosition> line : visualLines) {
            line.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
            appendLineSegments(line, minGapByPage, segments);
        }
        return segments;
    }

    /**
     * 将同一视觉行内的字符按栏间空白切分为一个或多个水平文本段。
     *
     * @param line         按 X 坐标排序的同一视觉行字符列表
     * @param minGapByPage 按页宽比例计算的最小分栏空白阈值（pt）
     * @param out          用于收集输出文本段的目标列表
     */
    private static void appendLineSegments(List<TextPosition> line, float minGapByPage, List<TextSegment> out) {
        StringBuilder sb = new StringBuilder();
        float segStartX = -1f;
        float segEndX = -1f;
        float segY = 0f;
        float maxHeight = 0f;
        float prevEndX = -1f;
        float prevWidth = 0f;

        for (TextPosition pos : line) {
            String u = pos.getUnicode();
            if (u == null || u.isEmpty()) {
                continue;
            }
            float x = pos.getXDirAdj();
            float w = Math.max(pos.getWidthDirAdj(), 1.0f);
            float endX = x + w;

            if (segStartX >= 0f) {
                float gap = x - prevEndX;
                float splitGap = Math.max(minGapByPage, prevWidth * SEGMENT_GAP_CHAR_MULTIPLIER);
                if (gap > splitGap) {
                    appendSegmentIfValid(out, new TextSegment(segStartX, segEndX, segY, maxHeight, sb.toString()));
                    segStartX = -1f;
                    sb.setLength(0);
                } else if (gap > prevWidth * 0.35f && !sb.isEmpty() && sb.charAt(sb.length() - 1) != ' ' && !u.equals(" ")) {
                    sb.append(' ');
                }
            }

            if (segStartX < 0f) {
                if (u.isBlank()) {
                    continue;
                }
                segStartX = x;
                segY = pos.getYDirAdj();
                maxHeight = pos.getHeightDir();
            }
            sb.append(u);
            segEndX = Math.max(segEndX, endX);
            maxHeight = Math.max(maxHeight, pos.getHeightDir());
            prevEndX = endX;
            prevWidth = w;
        }
        if (segStartX >= 0f) {
            appendSegmentIfValid(out, new TextSegment(segStartX, segEndX, segY, maxHeight, sb.toString()));
        }
    }

    /**
     * 校验并输出已聚类的非空文本段。
     *
     * @param out       目标文本段输出列表
     * @param candidate 待校验的候选文本段
     */
    private static void appendSegmentIfValid(List<TextSegment> out, TextSegment candidate) {
        String text = candidate.text().trim();
        if (!text.isEmpty()) {
            out.add(new TextSegment(candidate.x(), candidate.endX(), candidate.y(),
                    Math.max(candidate.height(), 8.0f), text));
        }
    }

    /**
     * 在页面中部区间搜索双栏垂直空白沟（Gutter），满足严格双栏条件时返回最佳分割线。
     *
     * @param segments  页面水平文本段列表
     * @param pageWidth 页面宽度（pt）
     * @return 最佳双栏分割线候选；不符合双栏特征时返回 {@code null}
     */
    private static GutterCandidate detectTwoColumnGutter(List<TextSegment> segments, float pageWidth) {
        if (segments.size() < RagConstants.PDF_TWO_COLUMN_MIN_LINES_PER_SIDE * 2) {
            return null;
        }
        float minX = (float) (pageWidth * RagConstants.PDF_TWO_COLUMN_GUTTER_MIN_RATIO);
        float maxX = (float) (pageWidth * RagConstants.PDF_TWO_COLUMN_GUTTER_MAX_RATIO);
        float step = Math.max(2.0f, pageWidth * GUTTER_SCAN_STEP_RATIO);
        float minGapWidth = (float) (pageWidth * RagConstants.PDF_TWO_COLUMN_GUTTER_MIN_GAP_RATIO);

        GutterCandidate best = null;
        for (float splitX = minX; splitX <= maxX; splitX += step) {
            GutterCandidate candidate = evaluateSplit(segments, splitX);
            if (candidate.leftCount() < RagConstants.PDF_TWO_COLUMN_MIN_LINES_PER_SIDE
                    || candidate.rightCount() < RagConstants.PDF_TWO_COLUMN_MIN_LINES_PER_SIDE) {
                continue;
            }
            double crossRatio = candidate.crossCount() / (double) segments.size();
            if (crossRatio > RagConstants.PDF_TWO_COLUMN_MAX_SPANNING_RATIO || candidate.gapWidth() < minGapWidth) {
                continue;
            }
            if (best == null
                    || candidate.crossCount() < best.crossCount()
                    || (candidate.crossCount() == best.crossCount() && candidate.gapWidth() > best.gapWidth())) {
                best = candidate;
            }
        }
        if (best != null && isLikelyCompactTable(segments, best.splitX())) {
            return null;
        }
        return best;
    }

    /**
     * 防误判守卫：当左右两侧文本段均非常短小（多为两列键值/参数表）时，拒绝将其当作双栏正文重排。
     *
     * @param segments 页面水平文本段列表
     * @param splitX   候选双栏分割线的 X 坐标（pt）
     * @return 若疑似紧凑键值表则返回 {@code true}
     */
    private static boolean isLikelyCompactTable(List<TextSegment> segments, float splitX) {
        int colSegCount = 0;
        int totalChars = 0;
        for (TextSegment seg : segments) {
            if (seg.endX() <= splitX + SPLIT_TOLERANCE_PT || seg.x() >= splitX - SPLIT_TOLERANCE_PT) {
                colSegCount++;
                totalChars += seg.text().length();
            }
        }
        if (colSegCount == 0) {
            return false;
        }
        return (totalChars / (double) colSegCount) < MIN_TWO_COLUMN_AVG_SEGMENT_CHARS;
    }

    /**
     * 评估指定 X 坐标作为双栏分割线的左右段数、跨栏段数与实际沟宽。
     *
     * @param segments 页面水平文本段列表
     * @param splitX   待评估的分割线 X 坐标（pt）
     * @return 该分割线的评估指标结果
     */
    private static GutterCandidate evaluateSplit(List<TextSegment> segments, float splitX) {
        int left = 0;
        int right = 0;
        int cross = 0;
        float maxLeftEnd = 0f;
        float minRightStart = Float.MAX_VALUE;

        for (TextSegment seg : segments) {
            if (seg.endX() <= splitX + SPLIT_TOLERANCE_PT) {
                left++;
                maxLeftEnd = Math.max(maxLeftEnd, seg.endX());
            } else if (seg.x() >= splitX - SPLIT_TOLERANCE_PT) {
                right++;
                minRightStart = Math.min(minRightStart, seg.x());
            } else {
                cross++;
            }
        }
        float gap = (left > 0 && right > 0) ? (minRightStart - maxLeftEnd) : 0f;
        return new GutterCandidate(splitX, left, right, cross, gap);
    }

    /**
     * 按「顶部通栏 → 区间双栏（先左后右）→ 底部通栏」顺序重排文本段。
     *
     * @param segments 页面水平文本段列表
     * @param splitX   双栏中轴分割线 X 坐标（pt）
     * @return 按真实阅读顺序重排后的页面文本
     */
    private static String reorderTwoColumnSegments(List<TextSegment> segments, float splitX) {
        List<TextSegment> spanning = new ArrayList<>();
        List<TextSegment> columnSegs = new ArrayList<>();
        for (TextSegment seg : segments) {
            if (seg.endX() <= splitX + SPLIT_TOLERANCE_PT || seg.x() >= splitX - SPLIT_TOLERANCE_PT) {
                columnSegs.add(seg);
            } else {
                spanning.add(seg);
            }
        }
        spanning.sort(Comparator.comparingDouble(TextSegment::y));

        StringBuilder out = new StringBuilder();
        float bandTop = -Float.MAX_VALUE;
        for (TextSegment span : spanning) {
            appendTwoColumnBand(columnSegs, new ColumnBand(bandTop, span.y(), splitX), out);
            appendLine(out, span.text());
            bandTop = span.y();
        }
        appendTwoColumnBand(columnSegs, new ColumnBand(bandTop, Float.MAX_VALUE, splitX), out);
        return out.toString().trim();
    }

    /**
     * 输出位于指定垂直区间内的左右两栏正文（先左后右）。
     *
     * @param columnSegs 全部非通栏文本段列表
     * @param band       当前双栏垂直区块范围与中轴配置
     * @param out        输出文本缓冲区
     */
    private static void appendTwoColumnBand(List<TextSegment> columnSegs, ColumnBand band, StringBuilder out) {
        List<TextSegment> leftCol = new ArrayList<>();
        List<TextSegment> rightCol = new ArrayList<>();
        for (TextSegment seg : columnSegs) {
            if (seg.y() <= band.top() || seg.y() > band.bottom()) {
                continue;
            }
            if (seg.endX() <= band.splitX() + SPLIT_TOLERANCE_PT) {
                leftCol.add(seg);
            } else {
                rightCol.add(seg);
            }
        }
        appendColumnLines(leftCol, out);
        if (!leftCol.isEmpty() && !rightCol.isEmpty() && !out.isEmpty()) {
            out.append('\n');
        }
        appendColumnLines(rightCol, out);
    }

    /**
     * 按自上而下顺序输出单栏内文本段，并根据垂直行距保留段落空行。
     *
     * @param colSegs 单栏内的文本段列表
     * @param out     输出文本缓冲区
     */
    private static void appendColumnLines(List<TextSegment> colSegs, StringBuilder out) {
        if (colSegs.isEmpty()) {
            return;
        }
        colSegs.sort(Comparator.comparingDouble(TextSegment::y).thenComparingDouble(TextSegment::x));
        float prevY = -1f;
        float prevHeight = 10f;
        for (TextSegment seg : colSegs) {
            if (prevY >= 0f && (seg.y() - prevY) > prevHeight * PARAGRAPH_GAP_MULTIPLIER) {
                out.append('\n');
            }
            appendLine(out, seg.text());
            prevY = seg.y();
            prevHeight = seg.height();
        }
    }

    /**
     * 向输出缓冲区追加一行文本。
     *
     * @param out  输出文本缓冲区
     * @param text 待追加的单行文本
     */
    private static void appendLine(StringBuilder out, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        out.append(text.trim()).append('\n');
    }

    /** 继承 PDFBox {@link PDFTextStripper} 收集当前页所有非空白字符坐标。 */
    private static final class PositionCollectorStripper extends PDFTextStripper {
        private final List<TextPosition> positions = new ArrayList<>();

        /**
         * 构造单页字符位置采集器。
         *
         * @throws IOException PDFBox 基类初始化异常
         */
        private PositionCollectorStripper() throws IOException {
            super();
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            if (textPositions != null) {
                positions.addAll(textPositions);
            }
            super.writeString(text, textPositions);
        }
    }
}
