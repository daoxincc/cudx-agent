package com.cudx.cloud.retrieval.parser.format;

import org.apache.pdfbox.text.TextPosition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * PDF 原生结构化表格提取器（兼容有线网格表、合并单元格表与无竖线三线表）。
 * <p>
 * 结合 {@link PdfPageLayoutAnalyzer} 提取的矢量框线与 PDFBox 精确字符坐标，编排两阶段提取策略：
 * <ol>
 *     <li><b>有线表格（Lattice）</b>：委托 {@link PdfLatticeTableExtractor} 聚类相交框线并还原合并单元格；</li>
 *     <li><b>无竖线 / 三线表（Stream）</b>：委托 {@link PdfStreamTableExtractor} 对剩余字符做列投影聚类与续行合并。</li>
 * </ol>
 */
final class PdfTableExtractor {

    /** 网格内单元格文字匹配时的边界外扩容差（pt） */
    static final float CELL_TEXT_PADDING = 2.0f;
    /** 视觉行聚类最小 Y 容差（pt） */
    private static final float MIN_LINE_Y_TOL = 2.5f;

    /**
     * 页面矩形边界盒（左上角原点坐标系）。
     *
     * @param x1 左边界 X 坐标
     * @param y1 上边界 Y 坐标
     * @param x2 右边界 X 坐标
     * @param y2 下边界 Y 坐标
     */
    record RectBox(float x1, float y1, float x2, float y2) {
        /**
         * 判断给定点是否落在矩形区域内（带容差）。
         *
         * @param x   点 X 坐标
         * @param y   点 Y 坐标
         * @param pad 外扩容差
         * @return 落在区域内返回 {@code true}
         */
        boolean contains(float x, float y, float pad) {
            return x >= x1 - pad && x <= x2 + pad && y >= y1 - pad && y <= y2 + pad;
        }

        /**
         * 判断两个矩形是否存在面积重叠。
         *
         * @param other 另一个矩形边界盒
         * @return 存在重叠返回 {@code true}
         */
        boolean overlaps(RectBox other) {
            return this.x1 < other.x2 && this.x2 > other.x1
                    && this.y1 < other.y2 && this.y2 > other.y1;
        }
    }

    /**
     * 已提取的单个表格区域及其结构化文本。
     *
     * @param bounds     表格边界盒
     * @param extraction 结构化表格提取结果
     * @param ruled      是否为有线表格
     */
    record TableRegion(RectBox bounds, StructuredParserSupport.TableExtraction extraction, boolean ruled) {}

    /** 禁止外部实例化 PDF 表格提取工具类。 */
    private PdfTableExtractor() {
    }

    /**
     * 提取当前 PDF 页面中的所有结构化表格区域（按自上而下阅读顺序返回）。
     *
     * @param positions 当前页全部字符位置列表
     * @param analysis  当前页矢量框线与视觉特征分析结果
     * @return 提取出的表格区域列表
     */
    static List<TableRegion> extractTables(
            List<TextPosition> positions,
            PdfPageLayoutAnalyzer.PageVisualAnalysis analysis
    ) {
        if (positions == null || positions.isEmpty() || analysis == null) {
            return List.of();
        }
        List<TableRegion> results = new ArrayList<>();
        List<RectBox> occupied = new ArrayList<>();

        // 1. 优先提取有线网格表格（Lattice）
        List<TableRegion> latticeTables = PdfLatticeTableExtractor.extract(positions, analysis);
        for (TableRegion region : latticeTables) {
            results.add(region);
            occupied.add(region.bounds());
        }

        // 2. 在剩余字符中探测无竖线/三线表格（Stream）
        List<TextPosition> remaining = filterOutsideRegions(positions, occupied);
        List<TableRegion> streamTables = PdfStreamTableExtractor.extract(remaining, analysis.pageWidth());
        for (TableRegion region : streamTables) {
            boolean collides = occupied.stream().anyMatch(box -> box.overlaps(region.bounds()));
            if (!collides) {
                results.add(region);
                occupied.add(region.bounds());
            }
        }

        results.sort(Comparator.comparingDouble(r -> r.bounds().y1()));
        return results;
    }

    /**
     * 过滤出未落在已识别表格区域内的字符位置列表。
     *
     * @param positions 原始字符位置列表
     * @param regions   已占用的表格边界盒列表
     * @return 落在所有表格区域之外的字符列表
     */
    static List<TextPosition> filterOutsideRegions(List<TextPosition> positions, List<RectBox> regions) {
        if (regions == null || regions.isEmpty()) {
            return positions;
        }
        List<TextPosition> out = new ArrayList<>(positions.size());
        for (TextPosition pos : positions) {
            float cx = pos.getXDirAdj() + pos.getWidthDirAdj() / 2f;
            float cy = pos.getYDirAdj() - pos.getHeightDir() * 0.35f;
            boolean inside = false;
            for (RectBox box : regions) {
                if (box.contains(cx, cy, CELL_TEXT_PADDING)) {
                    inside = true;
                    break;
                }
            }
            if (!inside) {
                out.add(pos);
            }
        }
        return out;
    }

    /**
     * 将无序字符位置按 Y 坐标聚类为自上而下的视觉行（行内按 X 排序）。
     *
     * @param positions 原始字符位置列表
     * @return 按自上而下顺序排列的视觉行列表
     */
    static List<List<TextPosition>> groupIntoVisualLines(List<TextPosition> positions) {
        List<TextPosition> sorted = new ArrayList<>(positions);
        sorted.sort(Comparator.comparingDouble(TextPosition::getYDirAdj)
                .thenComparingDouble(TextPosition::getXDirAdj));
        List<List<TextPosition>> lines = new ArrayList<>();
        for (TextPosition pos : sorted) {
            if (lines.isEmpty()) {
                List<TextPosition> first = new ArrayList<>();
                first.add(pos);
                lines.add(first);
                continue;
            }
            List<TextPosition> current = lines.getLast();
            TextPosition anchor = current.getFirst();
            float yTol = Math.max(MIN_LINE_Y_TOL, anchor.getHeightDir() * 0.45f);
            if (Math.abs(pos.getYDirAdj() - anchor.getYDirAdj()) <= yTol) {
                current.add(pos);
            } else {
                List<TextPosition> next = new ArrayList<>();
                next.add(pos);
                lines.add(next);
            }
        }
        for (List<TextPosition> line : lines) {
            line.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
        }
        return lines;
    }

    /**
     * 将同一行内的字符拼接为自然文本并按间距补空格。
     *
     * @param line 按 X 坐标排序的同一视觉行字符列表
     * @return 拼接后的单行自然文本
     */
    static String joinLineText(List<TextPosition> line) {
        StringBuilder sb = new StringBuilder();
        float prevEndX = -1f;
        float prevW = 0f;
        for (TextPosition p : line) {
            String u = p.getUnicode();
            if (u == null || u.isEmpty()) {
                continue;
            }
            float x = p.getXDirAdj();
            float w = Math.max(p.getWidthDirAdj(), 1.0f);
            if (prevEndX >= 0f && (x - prevEndX) > prevW * 0.35f
                    && !sb.isEmpty() && sb.charAt(sb.length() - 1) != ' ' && !u.equals(" ")) {
                sb.append(' ');
            }
            sb.append(u);
            prevEndX = x + w;
            prevW = w;
        }
        return sb.toString();
    }
}
