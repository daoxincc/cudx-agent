package com.cudx.cloud.retrieval.parser.format;

import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.util.Matrix;

import java.awt.geom.Point2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF 页面矢量图形与视觉特征分析器（基于 PDFBox 3.0 {@link PDFGraphicsStreamEngine}）。
 * <p>
 * 一次页面流扫描同时完成两项职责：
 * <ul>
 *     <li>提取用于有线/三线表格识别的水平线段与垂直线段（兼容描边线与细长填充矩形边框）；</li>
 *     <li>统计有效内嵌位图、面积占比与非表格矢量绘图复杂度，供多模态视觉解析器判断页面是否含图表或为扫描件。</li>
 * </ul>
 * 所有坐标均统一归一化为与 {@link org.apache.pdfbox.text.TextPosition#getYDirAdj()} 一致的「左上角原点、Y 向下递增」坐标系。
 */
public final class PdfPageLayoutAnalyzer extends PDFGraphicsStreamEngine {

    /** 判定线段为水平或垂直的坐标误差容差（pt） */
    private static final float AXIS_TOLERANCE = 1.5f;
    /** 纳入表格框线候选的最小线段长度（pt） */
    private static final float MIN_LINE_LENGTH = 8.0f;
    /** 细长填充矩形被视作表格框线的最大厚度（pt） */
    private static final float MAX_RULE_THICKNESS = 4.0f;
    /** 填充色带（如深色表头/斑马纹行）最小宽度占页宽比例 */
    private static final float HEADER_BAND_MIN_WIDTH_RATIO = 0.35f;
    /** 填充色带（如深色表头/斑马纹行）最小高度（pt） */
    private static final float HEADER_BAND_MIN_HEIGHT = 12.0f;
    /** 填充色带（如深色表头/斑马纹行）最大高度（pt） */
    private static final float HEADER_BAND_MAX_HEIGHT = 72.0f;
    /** 判定为有效内嵌图片的最小单边尺寸（pt，过滤小 Logo/装饰图标） */
    private static final float MIN_SIGNIFICANT_IMAGE_PT = 48.0f;
    /** 判定为有效内嵌图片的最小页面面积占比 */
    private static final double MIN_SIGNIFICANT_IMAGE_AREA_RATIO = 0.015;
    /** 判定页面含复杂矢量图表（柱状图/折线图/流程图等）的最小非框线矢量操作数 */
    private static final int COMPLEX_VECTOR_OP_THRESHOLD = 18;
    /** 判定页面可能为扫描件的纯文本字符数上限 */
    private static final int SCANNED_PAGE_MAX_TEXT_CHARS = 60;
    /** 判定页面可能为扫描件的最低图片面积占比 */
    private static final double SCANNED_PAGE_MIN_IMAGE_RATIO = 0.25;

    /** 归一化轴对齐线段（左上原点坐标系）。 */
    public record AxisLine(float x1, float y1, float x2, float y2) {
        /** 是否为水平线段。 */
        public boolean isHorizontal() {
            return Math.abs(y2 - y1) <= AXIS_TOLERANCE;
        }

        /** 线段长度（pt）。 */
        public float length() {
            return isHorizontal() ? Math.abs(x2 - x1) : Math.abs(y2 - y1);
        }
    }

    /** 单页视觉特征与矢量结构分析结果。 */
    public record PageVisualAnalysis(
            float pageWidth,
            float pageHeight,
            List<AxisLine> horizontalLines,
            List<AxisLine> verticalLines,
            int significantImageCount,
            double imageAreaRatio,
            int nonTableVectorOpCount
    ) {
        /**
         * 判断当前页是否包含需要多模态视觉模型（VLM）介入的图表、位图或扫描内容。
         *
         * @param extractedTextLength 本页纯文本字符总数
         * @return 若含显著图表/图片、复杂矢量图或疑似扫描件则返回 {@code true}
         */
        public boolean needsVisionEnhancement(int extractedTextLength) {
            if (significantImageCount > 0) {
                return true;
            }
            if (nonTableVectorOpCount >= COMPLEX_VECTOR_OP_THRESHOLD) {
                return true;
            }
            return extractedTextLength <= SCANNED_PAGE_MAX_TEXT_CHARS
                    && imageAreaRatio >= SCANNED_PAGE_MIN_IMAGE_RATIO;
        }
    }

    private final float pageWidth;
    private final float pageHeight;
    private final float cropLowerLeftX;
    private final float cropUpperRightY;
    private final List<AxisLine> horizontalLines = new ArrayList<>();
    private final List<AxisLine> verticalLines = new ArrayList<>();
    private final List<Point2D.Float> currentSubpath = new ArrayList<>();
    /** 当前路径中由细长矩形或纯轴对齐线段构成的明确框线（描边与填充均无条件采纳） */
    private final List<AxisLine> pendingThinRules = new ArrayList<>();
    /** 当前路径中由常规矩形四边构成的候选框线（仅描边时采纳） */
    private final List<AxisLine> pendingRectOutlines = new ArrayList<>();
    /** 当前路径中由表格表头/斑马纹色带矩形上下边构成的候选水平线（填充时采纳） */
    private final List<AxisLine> pendingBandEdges = new ArrayList<>();
    private int pendingNonAxisPrimitives = 0;
    private int significantImageCount = 0;
    private double totalSignificantImageArea = 0.0;
    private int nonTableVectorOpCount = 0;
    private Point2D.Float currentPoint;

    /**
     * 构造单页 PDF 矢量版面分析器并初始化页面裁切盒坐标系。
     *
     * @param page 目标 PDF 页面
     */
    private PdfPageLayoutAnalyzer(PDPage page) {
        super(page);
        PDRectangle box = page.getCropBox() != null ? page.getCropBox() : page.getMediaBox();
        this.pageWidth = box != null ? box.getWidth() : 0f;
        this.pageHeight = box != null ? box.getHeight() : 0f;
        this.cropLowerLeftX = box != null ? box.getLowerLeftX() : 0f;
        this.cropUpperRightY = box != null ? box.getUpperRightY() : this.pageHeight;
    }

    /**
     * 对指定 PDF 页面执行一次完整矢量与视觉元素扫描。
     *
     * @param page 目标 PDF 页面
     * @return 页面矢量框线与视觉特征分析结果
     * @throws IOException 解析页面内容流失败时抛出
     */
    public static PageVisualAnalysis analyze(PDPage page) throws IOException {
        PdfPageLayoutAnalyzer analyzer = new PdfPageLayoutAnalyzer(page);
        if (analyzer.pageWidth > 0f && analyzer.pageHeight > 0f) {
            analyzer.processPage(page);
        }
        double pageArea = Math.max(1.0, (double) analyzer.pageWidth * analyzer.pageHeight);
        double areaRatio = Math.min(1.0, analyzer.totalSignificantImageArea / pageArea);
        return new PageVisualAnalysis(
                analyzer.pageWidth,
                analyzer.pageHeight,
                List.copyOf(analyzer.horizontalLines),
                List.copyOf(analyzer.verticalLines),
                analyzer.significantImageCount,
                areaRatio,
                analyzer.nonTableVectorOpCount
        );
    }

    @Override
    public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        Point2D.Float a = toTopOrigin(p0);
        Point2D.Float b = toTopOrigin(p1);
        Point2D.Float c = toTopOrigin(p2);
        Point2D.Float d = toTopOrigin(p3);
        float minX = Math.min(Math.min(a.x, b.x), Math.min(c.x, d.x));
        float maxX = Math.max(Math.max(a.x, b.x), Math.max(c.x, d.x));
        float minY = Math.min(Math.min(a.y, b.y), Math.min(c.y, d.y));
        float maxY = Math.max(Math.max(a.y, b.y), Math.max(c.y, d.y));
        float w = maxX - minX;
        float h = maxY - minY;

        if (h <= MAX_RULE_THICKNESS && w >= MIN_LINE_LENGTH) {
            float midY = (minY + maxY) / 2f;
            pendingThinRules.add(new AxisLine(minX, midY, maxX, midY));
        } else if (w <= MAX_RULE_THICKNESS && h >= MIN_LINE_LENGTH) {
            float midX = (minX + maxX) / 2f;
            pendingThinRules.add(new AxisLine(midX, minY, midX, maxY));
        } else if (w >= MIN_LINE_LENGTH && h >= MIN_LINE_LENGTH) {
            // 常规矩形：描边时可视为四条表格框线；填充时若为横贯表头/行色带则取其上下边界
            pendingRectOutlines.add(new AxisLine(minX, minY, maxX, minY));
            pendingRectOutlines.add(new AxisLine(minX, maxY, maxX, maxY));
            pendingRectOutlines.add(new AxisLine(minX, minY, minX, maxY));
            pendingRectOutlines.add(new AxisLine(maxX, minY, maxX, maxY));
            if (w >= pageWidth * HEADER_BAND_MIN_WIDTH_RATIO
                    && h >= HEADER_BAND_MIN_HEIGHT && h <= HEADER_BAND_MAX_HEIGHT) {
                pendingBandEdges.add(new AxisLine(minX, minY, maxX, minY));
                pendingBandEdges.add(new AxisLine(minX, maxY, maxX, maxY));
            } else if (w < pageWidth * 0.85f && h < pageHeight * 0.85f) {
                pendingNonAxisPrimitives++;
            }
        }
        currentPoint = a;
    }

    @Override
    public void drawImage(PDImage pdImage) {
        if (pdImage == null) {
            return;
        }
        Matrix ctm = getGraphicsState().getCurrentTransformationMatrix();
        float w = Math.abs(ctm.getScalingFactorX());
        float h = Math.abs(ctm.getScalingFactorY());
        double pageArea = Math.max(1.0, (double) pageWidth * pageHeight);
        double imgArea = (double) w * h;
        if (w >= MIN_SIGNIFICANT_IMAGE_PT && h >= MIN_SIGNIFICANT_IMAGE_PT
                && (imgArea / pageArea) >= MIN_SIGNIFICANT_IMAGE_AREA_RATIO) {
            significantImageCount++;
            totalSignificantImageArea += imgArea;
        }
    }

    @Override
    public void clip(int windingRule) {
        // 裁剪路径不产出可见图形
    }

    @Override
    public void moveTo(float x, float y) {
        currentSubpath.clear();
        Point2D.Float pt = toTopOrigin(x, y);
        currentSubpath.add(pt);
        currentPoint = pt;
    }

    @Override
    public void lineTo(float x, float y) {
        Point2D.Float next = toTopOrigin(x, y);
        if (currentPoint != null) {
            recordSegmentCandidate(currentPoint, next);
        }
        currentSubpath.add(next);
        currentPoint = next;
    }

    @Override
    public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
        Point2D.Float end = toTopOrigin(x3, y3);
        pendingNonAxisPrimitives++;
        currentSubpath.add(end);
        currentPoint = end;
    }

    @Override
    public Point2D getCurrentPoint() {
        return currentPoint;
    }

    @Override
    public void closePath() {
        if (currentSubpath.size() >= 2 && currentPoint != null) {
            recordSegmentCandidate(currentPoint, currentSubpath.getFirst());
            currentPoint = currentSubpath.getFirst();
        }
    }

    @Override
    public void endPath() {
        clearPendingPath();
    }

    @Override
    public void strokePath() {
        commitPendingLines(true);
        clearPendingPath();
    }

    @Override
    public void fillPath(int windingRule) {
        // 填充路径时仅采纳细长规则线条（如 Word/Chrome 导出的表格线），大块填充计为矢量图形特征
        commitPendingLines(false);
        clearPendingPath();
    }

    @Override
    public void fillAndStrokePath(int windingRule) {
        commitPendingLines(true);
        clearPendingPath();
    }

    @Override
    public void shadingFill(COSName shadingName) {
        nonTableVectorOpCount++;
    }

    /**
     * 将一段起止点归类为轴对齐表格线或非轴对齐矢量图元（斜线/折线图）。
     *
     * @param start 线段起点坐标（左上角原点坐标系）
     * @param end   线段终点坐标（左上角原点坐标系）
     */
    private void recordSegmentCandidate(Point2D.Float start, Point2D.Float end) {
        float dx = Math.abs(end.x - start.x);
        float dy = Math.abs(end.y - start.y);
        if (dy <= AXIS_TOLERANCE && dx >= MIN_LINE_LENGTH) {
            float midY = (start.y + end.y) / 2f;
            pendingThinRules.add(new AxisLine(Math.min(start.x, end.x), midY, Math.max(start.x, end.x), midY));
        } else if (dx <= AXIS_TOLERANCE && dy >= MIN_LINE_LENGTH) {
            float midX = (start.x + end.x) / 2f;
            pendingThinRules.add(new AxisLine(midX, Math.min(start.y, end.y), midX, Math.max(start.y, end.y)));
        } else if (dx > AXIS_TOLERANCE && dy > AXIS_TOLERANCE && Math.hypot(dx, dy) >= 6.0) {
            pendingNonAxisPrimitives++;
        }
    }

    /**
     * 提交当前绘制路径上的有效线段与矢量统计。
     *
     * @param includeStrokeRects 是否将常规矩形四边作为描边框线纳入提交
     */
    private void commitPendingLines(boolean includeStrokeRects) {
        for (AxisLine rule : pendingThinRules) {
            addAxisLine(rule);
        }
        if (includeStrokeRects) {
            for (AxisLine line : pendingRectOutlines) {
                addAxisLine(line);
            }
        } else {
            for (AxisLine edge : pendingBandEdges) {
                addAxisLine(edge);
            }
            if (pendingNonAxisPrimitives > 0) {
                nonTableVectorOpCount += pendingNonAxisPrimitives;
            }
        }
    }

    /**
     * 按方向归类记录一条轴对齐矢量框线。
     *
     * @param line 水平或垂直轴对齐框线
     */
    private void addAxisLine(AxisLine line) {
        if (line.isHorizontal()) {
            horizontalLines.add(line);
        } else {
            verticalLines.add(line);
        }
    }

    /** 清空当前路径累积的待提交矢量图元缓存。 */
    private void clearPendingPath() {
        currentSubpath.clear();
        pendingThinRules.clear();
        pendingRectOutlines.clear();
        pendingBandEdges.clear();
        pendingNonAxisPrimitives = 0;
        currentPoint = null;
    }

    /**
     * 将二维点从设备/用户空间坐标转换为左上角原点坐标。
     *
     * @param raw 原始二维点坐标
     * @return 左上角原点坐标系下的点
     */
    private Point2D.Float toTopOrigin(Point2D raw) {
        return toTopOrigin((float) raw.getX(), (float) raw.getY());
    }

    /**
     * 将设备/用户空间坐标转换为左上角原点、Y 向下递增坐标。
     *
     * @param x 用户空间 X 坐标
     * @param y 用户空间 Y 坐标
     * @return 转换后的左上角原点坐标系二维点
     */
    private Point2D.Float toTopOrigin(float x, float y) {
        Point2D transformed = getGraphicsState().getCurrentTransformationMatrix().transformPoint(x, y);
        float normX = (float) transformed.getX() - cropLowerLeftX;
        float normY = cropUpperRightY - (float) transformed.getY();
        return new Point2D.Float(normX, normY);
    }
}
