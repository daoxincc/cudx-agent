package com.cudx.cloud.retrieval.parser.format;

import org.apache.pdfbox.text.TextPosition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * PDF 无竖线 / 三线表（Stream）提取器。
 * <p>
 * 对非框线区域的字符按视觉行切分水平段并基于 X 轴列区间投影聚类，
 * 支持单元格内换行续行合并，并通过平均单元字数阈值避免误伤双栏学术正文。
 */
final class PdfStreamTableExtractor {

    /** 无线表格判定最少连续行数 */
    private static final int STREAM_MIN_ROWS = 3;
    /** 两列无线表格单格最大平均字符数（与双栏长正文严格区分） */
    private static final double TWO_COL_TABLE_MAX_AVG_CELL_LEN = 26.0;
    /** 三列及以上无线表格单格最大平均字符数 */
    private static final double MULTI_COL_TABLE_MAX_AVG_CELL_LEN = 48.0;
    /** 无线表格同行间最大允许行距倍率 */
    private static final float STREAM_MAX_ROW_GAP_MULTIPLIER = 3.2f;

    /** 视觉行中的水平文本段。 */
    private record RowSeg(float x1, float x2, float y, float height, String text) {}

    /** 视觉行封装。 */
    private record VisualRow(float y, float minX, float maxX, float height, List<RowSeg> segments) {}

    private PdfStreamTableExtractor() {
    }

    /**
     * 探测无竖线 / 三线表区域：支持单元格内多行换行续行合并，避免表格被换行单元格截断。
     *
     * @param positions 排除有线表格后剩余的字符位置列表
     * @param pageWidth 页面宽度（pt）
     * @return 提取出的无线/三线表格区域列表
     */
    static List<PdfTableExtractor.TableRegion> extract(List<TextPosition> positions, float pageWidth) {
        if (positions.isEmpty() || pageWidth <= 0f) {
            return List.of();
        }
        List<VisualRow> rows = buildVisualRows(positions, pageWidth);
        if (rows.size() < STREAM_MIN_ROWS) {
            return List.of();
        }

        List<PdfTableExtractor.TableRegion> tables = new ArrayList<>();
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
                PdfTableExtractor.TableRegion region = tryBuildStreamTable(rows.subList(idx, end));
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
    private static PdfTableExtractor.TableRegion tryBuildStreamTable(List<VisualRow> candidateRows) {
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
        return new PdfTableExtractor.TableRegion(
                new PdfTableExtractor.RectBox(minX, minY, maxX, maxY), extraction, false);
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
        List<List<TextPosition>> lines = PdfTableExtractor.groupIntoVisualLines(positions);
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
                } else if (gap > prevW * 0.35f && !sb.isEmpty()
                        && sb.charAt(sb.length() - 1) != ' ' && !u.equals(" ")) {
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
}
