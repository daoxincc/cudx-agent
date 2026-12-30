package com.cudx.cloud.retrieval.parser.format;

import org.apache.pdfbox.text.TextPosition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * PDF 原生结构化表格提取器（兼容有线网格表、合并单元格表与无竖线三线表）。
 * <p>
 * 结合 {@link PdfPageLayoutAnalyzer} 提取的矢量框线与 PDFBox 精确字符坐标，采用两阶段提取策略：
 * <ol>
 *     <li><b>有线表格（Lattice）</b>：聚类相交的水平/垂直框线形成网格，检测缺失内边框还原跨行/跨列合并单元格，
 *     调用 {@link StructuredParserSupport#buildStructuredTable(List)} 输出标准 Markdown 或无损 HTML 表格；</li>
 *     <li><b>无竖线 / 三线表（Stream）</b>：对非框线区域的字符段按列边界投影聚类，识别连续对齐的多列表格区域
 *     并输出标准 Markdown 表格，同时避免误伤双栏学术正文。</li>
 * </ol>
 */
final class PdfTableExtractor {

    /** 框线坐标合并与交点判定容差（pt） */
    private static final float LINE_MERGE_TOLERANCE = 3.0f;
    /** 网格边界线最小覆盖率（防止无关短线混入整表网格） */
    private static final float EDGE_COVERAGE_THRESHOLD = 0.55f;
    /** 网格内单元格文字匹配时的边界外扩容差（pt） */
    private static final float CELL_TEXT_PADDING = 2.0f;
    /** 视觉行聚类最小 Y 容差（pt） */
    private static final float MIN_LINE_Y_TOL = 2.5f;
    /** 无线表格判定最少连续行数 */
    private static final int STREAM_MIN_ROWS = 3;
    /** 两列无线表格单格最大平均字符数（与双栏长正文严格区分） */
    private static final double TWO_COL_TABLE_MAX_AVG_CELL_LEN = 26.0;
    /** 三列及以上无线表格单格最大平均字符数 */
    private static final double MULTI_COL_TABLE_MAX_AVG_CELL_LEN = 48.0;
    /** 无线表格同行间最大允许行距倍率 */
    private static final float STREAM_MAX_ROW_GAP_MULTIPLIER = 3.2f;

    /** 页面矩形边界盒（左上角原点坐标系）。 */
    record RectBox(float x1, float y1, float x2, float y2) {
        /** 判断给定点是否落在矩形区域内（带容差）。 */
        boolean contains(float x, float y, float pad) {
            return x >= x1 - pad && x <= x2 + pad && y >= y1 - pad && y <= y2 + pad;
        }

        /** 判断两个矩形是否存在面积重叠。 */
        boolean overlaps(RectBox other) {
            return this.x1 < other.x2 && this.x2 > other.x1
                    && this.y1 < other.y2 && this.y2 > other.y1;
        }
    }

    /** 已提取的单个表格区域及其结构化文本。 */
    record TableRegion(RectBox bounds, StructuredParserSupport.TableExtraction extraction, boolean ruled) {}

    /** 表格网格坐标模型。 */
    private record GridModel(
            List<Float> xs,
            List<Float> ys,
            List<PdfPageLayoutAnalyzer.AxisLine> hLines,
            List<PdfPageLayoutAnalyzer.AxisLine> vLines
    ) {}

    /** 视觉行中的水平文本段。 */
    private record RowSeg(float x1, float x2, float y, float height, String text) {}

    /** 视觉行封装。 */
    private record VisualRow(float y, float minX, float maxX, float height, List<RowSeg> segments) {}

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
    static List<TableRegion> extractTables(List<TextPosition> positions,
                                           PdfPageLayoutAnalyzer.PageVisualAnalysis analysis) {
        if (positions == null || positions.isEmpty() || analysis == null) {
            return List.of();
        }
        List<TableRegion> results = new ArrayList<>();
        List<RectBox> occupied = new ArrayList<>();

        // 1. 优先提取有线网格表格（Lattice）
        List<TableRegion> latticeTables = extractLatticeTables(positions, analysis);
        for (TableRegion region : latticeTables) {
            results.add(region);
            occupied.add(region.bounds());
        }

        // 2. 在剩余字符中探测无竖线/三线表格（Stream）
        List<TextPosition> remaining = filterOutsideRegions(positions, occupied);
        List<TableRegion> streamTables = extractStreamTables(remaining, analysis.pageWidth());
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

    /** 过滤出未落在已识别表格区域内的字符位置列表。 */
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
     * 基于水平与垂直矢量框线交点聚类提取有线网格表格。
     *
     * @param positions 当前页字符位置列表
     * @param analysis  当前页矢量框线与视觉特征分析结果
     * @return 提取出的有线网格表格区域列表
     */
    private static List<TableRegion> extractLatticeTables(List<TextPosition> positions,
                                                          PdfPageLayoutAnalyzer.PageVisualAnalysis analysis) {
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
        List<TableRegion> tables = new ArrayList<>();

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
            TableRegion region = buildLatticeRegion(positions, compH, compV);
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
    private static TableRegion buildLatticeRegion(List<TextPosition> positions,
                                                  List<PdfPageLayoutAnalyzer.AxisLine> compH,
                                                  List<PdfPageLayoutAnalyzer.AxisLine> compV) {
        List<Float> ys = clusterCoordinates(compH.stream().map(PdfPageLayoutAnalyzer.AxisLine::y1).toList());
        List<Float> xs = clusterCoordinates(compV.stream().map(PdfPageLayoutAnalyzer.AxisLine::x1).toList());
        if (ys.size() < 3 || xs.size() < 3) {
            return null;
        }
        RectBox bounds = new RectBox(xs.getFirst(), ys.getFirst(), xs.getLast(), ys.getLast());
        List<TextPosition> tableChars = positions.stream()
                .filter(p -> bounds.contains(p.getXDirAdj() + p.getWidthDirAdj() / 2f,
                        p.getYDirAdj() - p.getHeightDir() * 0.35f, CELL_TEXT_PADDING))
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

                RectBox cellBox = new RectBox(xs.get(c), ys.get(r), xs.get(c + colSpan), ys.get(r + rowSpan));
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
        return new TableRegion(bounds, extraction, true);
    }

    /** 单元格跨行跨列坐标范围。 */
    private record CellSpan(int startR, int startC, int rowSpan, int colSpan) {}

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
    private static boolean hasVerticalEdge(List<PdfPageLayoutAnalyzer.AxisLine> vLines,
                                           float x, float y1, float y2) {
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
    private static boolean hasHorizontalEdge(List<PdfPageLayoutAnalyzer.AxisLine> hLines,
                                             float y, float x1, float x2) {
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
    private static String extractTextInCell(List<TextPosition> chars, RectBox box,
                                            boolean isLastCol, boolean isLastRow) {
        List<TextPosition> inside = new ArrayList<>();
        float rightEdge = isLastCol ? box.x2() + CELL_TEXT_PADDING : box.x2();
        float bottomEdge = isLastRow ? box.y2() + CELL_TEXT_PADDING : box.y2();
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
        List<List<TextPosition>> lines = groupIntoVisualLines(inside);
        StringBuilder sb = new StringBuilder();
        for (List<TextPosition> line : lines) {
            String lineText = joinLineText(line).trim();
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
     * 探测无竖线 / 三线表区域：支持单元格内多行换行续行合并，避免表格被换行单元格截断。
     *
     * @param positions 排除有线表格后剩余的字符位置列表
     * @param pageWidth 页面宽度（pt）
     * @return 提取出的无线/三线表格区域列表
     */
    private static List<TableRegion> extractStreamTables(List<TextPosition> positions, float pageWidth) {
        if (positions.isEmpty() || pageWidth <= 0f) {
            return List.of();
        }
        List<VisualRow> rows = buildVisualRows(positions, pageWidth);
        if (rows.size() < STREAM_MIN_ROWS) {
            return List.of();
        }

        List<TableRegion> tables = new ArrayList<>();
        int idx = 0;
        while (idx < rows.size()) {
            if (rows.get(idx).segments().size() < 2) {
                idx++;
                continue;
            }
            int end = idx + 1;
            int multiSegRows = 1;
            while (end < rows.size()) {
                VisualRow prev = rows.get(end - 1);
                VisualRow curr = rows.get(end);
                float gap = curr.y() - prev.y();
                float maxGap = Math.max(prev.height(), curr.height()) * STREAM_MAX_ROW_GAP_MULTIPLIER;
                if (gap > maxGap) {
                    break;
                }
                if (curr.segments().size() >= 2) {
                    multiSegRows++;
                    end++;
                    continue;
                }
                // 单段行若紧贴上一行且短于页宽一半，极可能是某单元格的换行续行（如“公开 / Red 低拒”下一行的“答”）
                RowSeg sole = curr.segments().getFirst();
                float wrapGapLimit = Math.max(prev.height(), curr.height()) * 2.1f;
                boolean likelyWrappedCell = gap <= wrapGapLimit
                        && (sole.x2() - sole.x1()) < pageWidth * 0.45f;
                if (!likelyWrappedCell) {
                    break;
                }
                end++;
            }
            if (multiSegRows >= STREAM_MIN_ROWS) {
                TableRegion region = tryBuildStreamTable(rows.subList(idx, end));
                if (region != null) {
                    tables.add(region);
                }
            }
            idx = end;
        }
        return tables;
    }

    /**
     * 尝试将连续多段行（含夹杂的单元格续行）聚类为列对齐的无线表格，过滤掉双栏正文等误匹配。
     *
     * @param candidateRows 连续的候选视觉行列表
     * @return 构建成功的无线表格区域；不符合表格列对齐特征时返回 {@code null}
     */
    private static TableRegion tryBuildStreamTable(List<VisualRow> candidateRows) {
        List<VisualRow> multiRows = candidateRows.stream().filter(r -> r.segments().size() >= 2).toList();
        List<float[]> colBands = clusterColumnBands(multiRows);
        int colCount = colBands.size();
        if (colCount < 2 || colCount > 12) {
            return null;
        }

        int totalCells = 0;
        int totalChars = 0;
        int alignedRows = 0;
        List<List<String>> tableRows = new ArrayList<>();
        float minX = Float.MAX_VALUE;
        float maxX = 0f;
        float minY = Float.MAX_VALUE;
        float maxY = 0f;

        for (VisualRow row : candidateRows) {
            // 单段续行直接并入上一逻辑行对应列，避免多出空单元格碎片行
            if (row.segments().size() == 1 && !tableRows.isEmpty()) {
                RowSeg sole = row.segments().getFirst();
                int colIdx = findBestColumn(colBands, sole.x1(), sole.x2());
                if (colIdx >= 0) {
                    List<String> prevRow = tableRows.getLast();
                    String clean = StructuredParserSupport.sanitizeTableCell(sole.text());
                    if (!clean.isEmpty()) {
                        String existing = prevRow.get(colIdx);
                        prevRow.set(colIdx, existing.isEmpty() ? clean : existing + " " + clean);
                        totalChars += clean.length();
                    }
                    minX = Math.min(minX, row.minX());
                    maxX = Math.max(maxX, row.maxX());
                    maxY = Math.max(maxY, row.y() + 2f);
                    continue;
                }
            }

            String[] cells = new String[colCount];
            for (int c = 0; c < colCount; c++) {
                cells[c] = "";
            }
            int hitCols = 0;
            for (RowSeg seg : row.segments()) {
                int colIdx = findBestColumn(colBands, seg.x1(), seg.x2());
                if (colIdx >= 0) {
                    if (cells[colIdx].isEmpty()) {
                        hitCols++;
                    } else {
                        cells[colIdx] += " ";
                    }
                    cells[colIdx] += seg.text();
                }
            }
            if (hitCols >= 2) {
                alignedRows++;
            }
            List<String> sanitized = new ArrayList<>(colCount);
            for (String cell : cells) {
                String clean = StructuredParserSupport.sanitizeTableCell(cell);
                sanitized.add(clean);
                if (!clean.isEmpty()) {
                    totalCells++;
                    totalChars += clean.length();
                }
            }
            tableRows.add(sanitized);
            minX = Math.min(minX, row.minX());
            maxX = Math.max(maxX, row.maxX());
            minY = Math.min(minY, row.y() - row.height());
            maxY = Math.max(maxY, row.y() + 2f);
        }

        if (alignedRows < STREAM_MIN_ROWS || totalCells < colCount * 2) {
            return null;
        }
        double avgCellLen = totalChars / (double) totalCells;
        double maxAvgLen = (colCount == 2) ? TWO_COL_TABLE_MAX_AVG_CELL_LEN : MULTI_COL_TABLE_MAX_AVG_CELL_LEN;
        if (avgCellLen > maxAvgLen) {
            return null;
        }
        StructuredParserSupport.TableExtraction extraction = StructuredParserSupport.buildMarkdownTable(tableRows);
        if (extraction.markdown().isBlank()) {
            return null;
        }
        return new TableRegion(new RectBox(minX, minY, maxX, maxY), extraction, false);
    }

    /**
     * 通过 X 轴区间投影合并聚类所有候选列区间。
     *
     * @param rows 包含多个水平段的视觉行列表
     * @return 合并排序后的列 X 区间列表（每项为 {@code [startX, endX]}）
     */
    private static List<float[]> clusterColumnBands(List<VisualRow> rows) {
        List<float[]> intervals = new ArrayList<>();
        for (VisualRow row : rows) {
            for (RowSeg seg : row.segments()) {
                intervals.add(new float[]{seg.x1(), seg.x2()});
            }
        }
        intervals.sort(Comparator.comparingDouble(a -> a[0]));
        List<float[]> merged = new ArrayList<>();
        for (float[] iv : intervals) {
            if (merged.isEmpty()) {
                merged.add(new float[]{iv[0], iv[1]});
                continue;
            }
            float[] last = merged.getLast();
            if (iv[0] <= last[1] + 4.0f) {
                last[1] = Math.max(last[1], iv[1]);
            } else {
                merged.add(new float[]{iv[0], iv[1]});
            }
        }
        return merged;
    }

    /**
     * 查找与水平段重叠度最高的列索引。
     *
     * @param colBands 聚类后的列 X 区间列表
     * @param x1       水平段左边界 X 坐标
     * @param x2       水平段右边界 X 坐标
     * @return 匹配度最高的列索引；未命中时返回 -1
     */
    private static int findBestColumn(List<float[]> colBands, float x1, float x2) {
        int bestIdx = -1;
        float bestOverlap = -1f;
        float center = (x1 + x2) / 2f;
        for (int i = 0; i < colBands.size(); i++) {
            float[] band = colBands.get(i);
            float ov = Math.min(x2, band[1]) - Math.max(x1, band[0]);
            if (ov > bestOverlap) {
                bestOverlap = ov;
                bestIdx = i;
            } else if (bestIdx < 0 && center >= band[0] && center <= band[1]) {
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    /**
     * 将字符按视觉行分组并按明显水平空白切分为文本段。
     *
     * @param positions 字符位置列表
     * @param pageWidth 页面宽度（pt）
     * @return 构建完成的视觉行列表
     */
    private static List<VisualRow> buildVisualRows(List<TextPosition> positions, float pageWidth) {
        List<List<TextPosition>> lines = groupIntoVisualLines(positions);
        float minGapByPage = pageWidth * 0.018f;
        List<VisualRow> rows = new ArrayList<>(lines.size());
        for (List<TextPosition> line : lines) {
            List<RowSeg> segs = splitLineIntoSegments(line, minGapByPage);
            if (segs.isEmpty()) {
                continue;
            }
            float minX = segs.getFirst().x1();
            float maxX = segs.getLast().x2();
            float y = segs.getFirst().y();
            float maxH = segs.stream().map(RowSeg::height).max(Float::compare).orElse(10f);
            rows.add(new VisualRow(y, minX, maxX, maxH, segs));
        }
        return rows;
    }

    /**
     * 将同一视觉行内的字符按列间空白切分为独立水平段。
     *
     * @param line         按 X 坐标排序的同一视觉行字符列表
     * @param minGapByPage 按页宽比例计算的最小列间距阈值（pt）
     * @return 切分后的水平文本段列表
     */
    private static List<RowSeg> splitLineIntoSegments(List<TextPosition> line, float minGapByPage) {
        List<RowSeg> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        float segStartX = -1f;
        float segEndX = -1f;
        float segY = 0f;
        float maxH = 8f;
        float prevEndX = -1f;
        float prevW = 0f;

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
                float splitGap = Math.max(minGapByPage, prevW * 2.2f);
                if (gap > splitGap) {
                    String txt = sb.toString().trim();
                    if (!txt.isEmpty()) {
                        out.add(new RowSeg(segStartX, segEndX, segY, maxH, txt));
                    }
                    segStartX = -1f;
                    sb.setLength(0);
                } else if (gap > prevW * 0.35f && !sb.isEmpty() && sb.charAt(sb.length() - 1) != ' ' && !u.equals(" ")) {
                    sb.append(' ');
                }
            }
            if (segStartX < 0f) {
                if (u.isBlank()) {
                    continue;
                }
                segStartX = x;
                segY = pos.getYDirAdj();
                maxH = Math.max(pos.getHeightDir(), 8f);
            }
            sb.append(u);
            segEndX = Math.max(segEndX, endX);
            maxH = Math.max(maxH, pos.getHeightDir());
            prevEndX = endX;
            prevW = w;
        }
        if (segStartX >= 0f) {
            String txt = sb.toString().trim();
            if (!txt.isEmpty()) {
                out.add(new RowSeg(segStartX, segEndX, segY, maxH, txt));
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
    private static List<List<TextPosition>> groupIntoVisualLines(List<TextPosition> positions) {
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
    private static String joinLineText(List<TextPosition> line) {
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

    /**
     * 合并共线且首尾相连或重叠的同类轴对齐线段。
     *
     * @param rawLines   原始轴对齐线段列表
     * @param horizontal 是否按水平线段规则合并（{@code false} 表示垂直线段）
     * @return 合并后的去重轴对齐线段列表
     */
    private static List<PdfPageLayoutAnalyzer.AxisLine> mergeCollinearLines(
            List<PdfPageLayoutAnalyzer.AxisLine> rawLines, boolean horizontal) {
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
