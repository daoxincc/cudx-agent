package com.cudx.cloud.retrieval.parser.format;

import org.apache.pdfbox.text.TextPosition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * PDF 有线网格表格（Lattice）提取器。
 * <p>
 * 负责合并共线矢量框线、按相交连通分量分离同页多张表格、
 * 通过缺失内边框还原跨行/跨列合并单元格，并过滤图表坐标轴伪网格。
 */
final class PdfLatticeTableExtractor {

    /** 框线坐标合并与交点判定容差（pt） */
    private static final float LINE_MERGE_TOLERANCE = 3.0f;
    /** 网格边界线最小覆盖率（防止无关短线混入整表网格） */
    private static final float EDGE_COVERAGE_THRESHOLD = 0.55f;

    /** 表格网格坐标模型。 */
    private record GridModel(
            List<Float> xs,
            List<Float> ys,
            List<PdfPageLayoutAnalyzer.AxisLine> hLines,
            List<PdfPageLayoutAnalyzer.AxisLine> vLines
    ) {}

    /** 单元格跨行跨列坐标范围。 */
    private record CellSpan(int startR, int startC, int rowSpan, int colSpan) {}

    private PdfLatticeTableExtractor() {
    }

    /**
     * 基于水平与垂直矢量框线交点聚类提取有线网格表格。
     *
     * @param positions 当前页字符位置列表
     * @param analysis  当前页矢量框线与视觉特征分析结果
     * @return 提取出的有线网格表格区域列表
     */
    static List<PdfTableExtractor.TableRegion> extract(
            List<TextPosition> positions,
            PdfPageLayoutAnalyzer.PageVisualAnalysis analysis
    ) {
        List<PdfPageLayoutAnalyzer.AxisLine> hLines = mergeCollinearLines(analysis.horizontalLines(), true);
        List<PdfPageLayoutAnalyzer.AxisLine> vLines = mergeCollinearLines(analysis.verticalLines(), false);
        if (hLines.size() < 3 || vLines.size() < 3) {
            return List.of();
        }

        // 构建水平线与垂直线的相交连通分量，分离同页中的多个独立表格
        int hCount = hLines.size();
        int vCount = vLines.size();
        boolean[] hVisited = new boolean[hCount];
        boolean[] vVisited = new boolean[vCount];
        List<PdfTableExtractor.TableRegion> tables = new ArrayList<>();

        for (int i = 0; i < hCount; i++) {
            if (hVisited[i]) {
                continue;
            }
            List<PdfPageLayoutAnalyzer.AxisLine> compH = new ArrayList<>();
            List<PdfPageLayoutAnalyzer.AxisLine> compV = new ArrayList<>();
            List<Integer> hQueue = new ArrayList<>();
            List<Integer> vQueue = new ArrayList<>();
            hVisited[i] = true;
            hQueue.add(i);

            int hPtr = 0;
            int vPtr = 0;
            while (hPtr < hQueue.size() || vPtr < vQueue.size()) {
                while (hPtr < hQueue.size()) {
                    PdfPageLayoutAnalyzer.AxisLine hl = hLines.get(hQueue.get(hPtr++));
                    compH.add(hl);
                    for (int vi = 0; vi < vCount; vi++) {
                        if (!vVisited[vi] && intersects(hl, vLines.get(vi))) {
                            vVisited[vi] = true;
                            vQueue.add(vi);
                        }
                    }
                }
                while (vPtr < vQueue.size()) {
                    PdfPageLayoutAnalyzer.AxisLine vl = vLines.get(vQueue.get(vPtr++));
                    compV.add(vl);
                    for (int hi = 0; hi < hCount; hi++) {
                        if (!hVisited[hi] && intersects(hLines.get(hi), vl)) {
                            hVisited[hi] = true;
                            hQueue.add(hi);
                        }
                    }
                }
            }

            if (compH.size() < 3 || compV.size() < 3) {
                continue;
            }
            PdfTableExtractor.TableRegion region = buildLatticeRegion(positions, compH, compV);
            if (region != null) {
                tables.add(region);
            }
        }
        return tables;
    }

    /**
     * 将单个连通框线分量构建为结构化表格（自动识别合并单元格）。
     *
     * @param positions 当前页字符位置列表
     * @param compH     同一连通分量内的水平框线列表
     * @param compV     同一连通分量内的垂直框线列表
     * @return 构建成功的有线表格区域；不符合有效表格条件时返回 {@code null}
     */
    private static PdfTableExtractor.TableRegion buildLatticeRegion(
            List<TextPosition> positions,
            List<PdfPageLayoutAnalyzer.AxisLine> compH,
            List<PdfPageLayoutAnalyzer.AxisLine> compV
    ) {
        List<Float> ys = clusterCoordinates(compH.stream().map(PdfPageLayoutAnalyzer.AxisLine::y1).toList());
        List<Float> xs = clusterCoordinates(compV.stream().map(PdfPageLayoutAnalyzer.AxisLine::x1).toList());
        if (ys.size() < 3 || xs.size() < 3) {
            return null;
        }
        PdfTableExtractor.RectBox bounds =
                new PdfTableExtractor.RectBox(xs.getFirst(), ys.getFirst(), xs.getLast(), ys.getLast());
        List<TextPosition> tableChars = positions.stream()
                .filter(p -> bounds.contains(p.getXDirAdj() + p.getWidthDirAdj() / 2f,
                        p.getYDirAdj() - p.getHeightDir() * 0.35f, PdfTableExtractor.CELL_TEXT_PADDING))
                .toList();
        if (tableChars.isEmpty()) {
            return null;
        }

        GridModel grid = new GridModel(xs, ys, compH, compV);
        int numRows = ys.size() - 1;
        int numCols = xs.size() - 1;
        boolean[][] consumed = new boolean[numRows][numCols];
        List<List<StructuredParserSupport.TableCellData>> rows = new ArrayList<>();
        int nonEmptyCells = 0;

        for (int r = 0; r < numRows; r++) {
            List<StructuredParserSupport.TableCellData> rowCells = new ArrayList<>();
            for (int c = 0; c < numCols; c++) {
                if (consumed[r][c]) {
                    continue;
                }
                int colSpan = computeColSpan(grid, r, c);
                int rowSpan = computeRowSpan(grid, r, c, colSpan);
                markConsumed(consumed, new CellSpan(r, c, rowSpan, colSpan));

                PdfTableExtractor.RectBox cellBox =
                        new PdfTableExtractor.RectBox(xs.get(c), ys.get(r), xs.get(c + colSpan), ys.get(r + rowSpan));
                boolean isLastCol = (c + colSpan >= numCols);
                boolean isLastRow = (r + rowSpan >= numRows);
                String cellText = extractTextInCell(tableChars, cellBox, isLastCol, isLastRow);
                if (!cellText.isEmpty()) {
                    nonEmptyCells++;
                }
                rowCells.add(new StructuredParserSupport.TableCellData(cellText, rowSpan, colSpan, r == 0));
            }
            if (!rowCells.isEmpty()) {
                rows.add(rowCells);
            }
        }
        if (rows.size() < 2 || nonEmptyCells < 2) {
            return null;
        }
        // 防图表矢量网格误判守卫：若大量空行或极低填充率（典型为柱状图/折线图坐标网格），放弃该伪网格避免吞并正文
        long nonEmptyRowCount = rows.stream()
                .filter(row -> row.stream().anyMatch(cell -> cell.text() != null && !cell.text().isBlank()))
                .count();
        int totalCells = rows.stream().mapToInt(List::size).sum();
        if (nonEmptyRowCount * 2 < rows.size() || (totalCells > 0 && (double) nonEmptyCells / totalCells < 0.25)) {
            return null;
        }
        StructuredParserSupport.TableExtraction extraction = StructuredParserSupport.buildStructuredTable(rows);
        if (extraction.markdown().isBlank()) {
            return null;
        }
        return new PdfTableExtractor.TableRegion(bounds, extraction, true);
    }

    /**
     * 通过检测右侧内部垂直线是否缺失计算单元格跨列数（colSpan）。
     *
     * @param grid 表格网格坐标模型
     * @param r    单元格起始行索引
     * @param c    单元格起始列索引
     * @return 计算得到的跨列合并数（最小为 1）
     */
    private static int computeColSpan(GridModel grid, int r, int c) {
        int numCols = grid.xs().size() - 1;
        int span = 1;
        float topY = grid.ys().get(r);
        float bottomY = grid.ys().get(r + 1);
        while (c + span < numCols) {
            float borderX = grid.xs().get(c + span);
            if (hasVerticalEdge(grid.vLines(), borderX, topY, bottomY)) {
                break;
            }
            span++;
        }
        return span;
    }

    /**
     * 通过检测下方内部水平线是否缺失计算单元格跨行数（rowSpan）。
     *
     * @param grid    表格网格坐标模型
     * @param r       单元格起始行索引
     * @param c       单元格起始列索引
     * @param colSpan 当前单元格已确定的跨列数
     * @return 计算得到的跨行合并数（最小为 1）
     */
    private static int computeRowSpan(GridModel grid, int r, int c, int colSpan) {
        int numRows = grid.ys().size() - 1;
        int span = 1;
        float leftX = grid.xs().get(c);
        float rightX = grid.xs().get(c + colSpan);
        while (r + span < numRows) {
            float borderY = grid.ys().get(r + span);
            if (hasHorizontalEdge(grid.hLines(), borderY, leftX, rightX)) {
                break;
            }
            span++;
        }
        return span;
    }

    /**
     * 将单元格跨度覆盖的网格位置标记为已消费，避免合并单元格被重复解析。
     *
     * @param consumed 网格消费标记二维数组
     * @param span     当前单元格的行列跨度
     */
    private static void markConsumed(boolean[][] consumed, CellSpan span) {
        for (int r = span.startR(); r < span.startR() + span.rowSpan() && r < consumed.length; r++) {
            for (int c = span.startC(); c < span.startC() + span.colSpan() && c < consumed[r].length; c++) {
                consumed[r][c] = true;
            }
        }
    }

    /**
     * 检查指定垂直网格段是否存在实际绘制的垂直框线。
     *
     * @param vLines 连通分量内的垂直框线列表
     * @param x      目标垂直线的 X 坐标
     * @param y1     目标线段上边界 Y 坐标
     * @param y2     目标线段下边界 Y 坐标
     * @return 若实际框线覆盖率达到阈值则返回 {@code true}
     */
    private static boolean hasVerticalEdge(
            List<PdfPageLayoutAnalyzer.AxisLine> vLines,
            float x,
            float y1,
            float y2
    ) {
        float targetLen = Math.max(1f, y2 - y1);
        float covered = 0f;
        for (PdfPageLayoutAnalyzer.AxisLine vl : vLines) {
            if (Math.abs(vl.x1() - x) <= LINE_MERGE_TOLERANCE) {
                float ov = Math.min(vl.y2(), y2) - Math.max(vl.y1(), y1);
                if (ov > 0f) {
                    covered += ov;
                }
            }
        }
        return (covered / targetLen) >= EDGE_COVERAGE_THRESHOLD;
    }

    /**
     * 检查指定水平网格段是否存在实际绘制的水平框线。
     *
     * @param hLines 连通分量内的水平框线列表
     * @param y      目标水平线的 Y 坐标
     * @param x1     目标线段左边界 X 坐标
     * @param x2     目标线段右边界 X 坐标
     * @return 若实际框线覆盖率达到阈值则返回 {@code true}
     */
    private static boolean hasHorizontalEdge(
            List<PdfPageLayoutAnalyzer.AxisLine> hLines,
            float y,
            float x1,
            float x2
    ) {
        float targetLen = Math.max(1f, x2 - x1);
        float covered = 0f;
        for (PdfPageLayoutAnalyzer.AxisLine hl : hLines) {
            if (Math.abs(hl.y1() - y) <= LINE_MERGE_TOLERANCE) {
                float ov = Math.min(hl.x2(), x2) - Math.max(hl.x1(), x1);
                if (ov > 0f) {
                    covered += ov;
                }
            }
        }
        return (covered / targetLen) >= EDGE_COVERAGE_THRESHOLD;
    }

    /**
     * 提取单个网格单元格内的全部文本（采用半开区间严格唯一归属，杜绝靠近边框的字符被相邻两列重复拾取）。
     *
     * @param chars     表格区域内的字符位置列表
     * @param box       当前单元格的矩形边界盒
     * @param isLastCol 是否位于表格最右侧一列
     * @param isLastRow 是否位于表格最底部一行
     * @return 拼接清洗后的单元格纯文本
     */
    private static String extractTextInCell(
            List<TextPosition> chars,
            PdfTableExtractor.RectBox box,
            boolean isLastCol,
            boolean isLastRow
    ) {
        List<TextPosition> inside = new ArrayList<>();
        float rightEdge = isLastCol ? box.x2() + PdfTableExtractor.CELL_TEXT_PADDING : box.x2();
        float bottomEdge = isLastRow ? box.y2() + PdfTableExtractor.CELL_TEXT_PADDING : box.y2();
        for (TextPosition p : chars) {
            float cx = p.getXDirAdj() + p.getWidthDirAdj() / 2f;
            float cy = p.getYDirAdj() - p.getHeightDir() * 0.35f;
            boolean inX = cx >= box.x1() && (isLastCol ? cx <= rightEdge : cx < rightEdge);
            boolean inY = cy >= box.y1() && (isLastRow ? cy <= bottomEdge : cy < bottomEdge);
            if (inX && inY) {
                inside.add(p);
            }
        }
        if (inside.isEmpty()) {
            return "";
        }
        List<List<TextPosition>> lines = PdfTableExtractor.groupIntoVisualLines(inside);
        StringBuilder sb = new StringBuilder();
        for (List<TextPosition> line : lines) {
            String lineText = PdfTableExtractor.joinLineText(line).trim();
            if (!lineText.isEmpty()) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(lineText);
            }
        }
        return sb.toString().trim();
    }

    /**
     * 合并共线且首尾相连或重叠的同类轴对齐线段。
     *
     * @param rawLines   原始轴对齐线段列表
     * @param horizontal 是否按水平线段规则合并（{@code false} 表示垂直线段）
     * @return 合并后的去重轴对齐线段列表
     */
    private static List<PdfPageLayoutAnalyzer.AxisLine> mergeCollinearLines(
            List<PdfPageLayoutAnalyzer.AxisLine> rawLines,
            boolean horizontal
    ) {
        if (rawLines.isEmpty()) {
            return List.of();
        }
        List<PdfPageLayoutAnalyzer.AxisLine> sorted = new ArrayList<>(rawLines);
        if (horizontal) {
            sorted.sort(Comparator.comparingDouble(PdfPageLayoutAnalyzer.AxisLine::y1)
                    .thenComparingDouble(PdfPageLayoutAnalyzer.AxisLine::x1));
        } else {
            sorted.sort(Comparator.comparingDouble(PdfPageLayoutAnalyzer.AxisLine::x1)
                    .thenComparingDouble(PdfPageLayoutAnalyzer.AxisLine::y1));
        }
        List<PdfPageLayoutAnalyzer.AxisLine> merged = new ArrayList<>();
        for (PdfPageLayoutAnalyzer.AxisLine line : sorted) {
            if (merged.isEmpty()) {
                merged.add(line);
                continue;
            }
            PdfPageLayoutAnalyzer.AxisLine prev = merged.getLast();
            if (horizontal) {
                if (Math.abs(line.y1() - prev.y1()) <= LINE_MERGE_TOLERANCE
                        && line.x1() <= prev.x2() + LINE_MERGE_TOLERANCE) {
                    float avgY = (prev.y1() + line.y1()) / 2f;
                    merged.set(merged.size() - 1, new PdfPageLayoutAnalyzer.AxisLine(
                            Math.min(prev.x1(), line.x1()), avgY, Math.max(prev.x2(), line.x2()), avgY));
                } else {
                    merged.add(line);
                }
            } else {
                if (Math.abs(line.x1() - prev.x1()) <= LINE_MERGE_TOLERANCE
                        && line.y1() <= prev.y2() + LINE_MERGE_TOLERANCE) {
                    float avgX = (prev.x1() + line.x1()) / 2f;
                    merged.set(merged.size() - 1, new PdfPageLayoutAnalyzer.AxisLine(
                            avgX, Math.min(prev.y1(), line.y1()), avgX, Math.max(prev.y2(), line.y2())));
                } else {
                    merged.add(line);
                }
            }
        }
        return merged;
    }

    /**
     * 判断一条水平线段与一条垂直线段是否在容差内相交。
     *
     * @param hLine 水平线段
     * @param vLine 垂直线段
     * @return 若两条线段在误差容差内相交则返回 {@code true}
     */
    private static boolean intersects(PdfPageLayoutAnalyzer.AxisLine hLine, PdfPageLayoutAnalyzer.AxisLine vLine) {
        return vLine.x1() >= hLine.x1() - LINE_MERGE_TOLERANCE
                && vLine.x1() <= hLine.x2() + LINE_MERGE_TOLERANCE
                && hLine.y1() >= vLine.y1() - LINE_MERGE_TOLERANCE
                && hLine.y1() <= vLine.y2() + LINE_MERGE_TOLERANCE;
    }

    /**
     * 将相近的网格线坐标聚类为有序唯一坐标轴刻度列表。
     *
     * @param raw 原始坐标值列表
     * @return 聚类去重并升序排列的坐标刻度列表
     */
    private static List<Float> clusterCoordinates(List<Float> raw) {
        List<Float> sorted = new ArrayList<>(raw);
        sorted.sort(Float::compare);
        List<Float> result = new ArrayList<>();
        for (float val : sorted) {
            if (result.isEmpty() || (val - result.getLast()) > LINE_MERGE_TOLERANCE) {
                result.add(val);
            } else {
                result.set(result.size() - 1, (result.getLast() + val) / 2f);
            }
        }
        return result;
    }
}
