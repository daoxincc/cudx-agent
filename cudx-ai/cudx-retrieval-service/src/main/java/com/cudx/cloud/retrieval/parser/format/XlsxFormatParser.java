package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Excel（.xlsx）工作簿格式解析器。
 * <p>
 * 按工作表提取表格数据并自动识别表头与合并单元格区域（{@code getMergedRegions}）；
 * 规整工作表输出简洁 Markdown 表格并支持大表行组分片复写表头，含复杂合并单元格的工作表无损输出 HTML 表格。
 */
@Component
public class XlsxFormatParser implements FormatDocumentParser {

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of("xlsx");
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) throws IOException {
        KbIngestionConfig cfg = ctx.ingestionConfig();
        List<DocumentBlock> blocks = new ArrayList<>();
        DataFormatter formatter = new DataFormatter();
        int order = 0;
        int sheetCount;
        int mergedRegionTotal = 0;

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(ctx.bytes()))) {
            sheetCount = workbook.getNumberOfSheets();
            for (int s = 0; s < sheetCount; s++) {
                Sheet sheet = workbook.getSheetAt(s);
                String sheetName = sheet.getSheetName() != null ? sheet.getSheetName().trim() : ("Sheet" + (s + 1));
                List<String> path = List.of(sheetName);
                blocks.add(new DocumentBlock(
                        order++, BlockType.HEADING, 2, path, s + 1, "## " + sheetName, List.of(), Map.of("sheetName", sheetName)
                ));

                List<CellRangeAddress> mergedRegions = sheet.getMergedRegions();
                mergedRegionTotal += mergedRegions.size();
                if (!mergedRegions.isEmpty()) {
                    StructuredParserSupport.TableExtraction mergedExt = extractMergedSheetTable(sheet, formatter, mergedRegions);
                    if (!mergedExt.markdown().isBlank()) {
                        blocks.add(new DocumentBlock(
                                order++, BlockType.TABLE, 0, path, s + 1, mergedExt.markdown(), mergedExt.headers(),
                                Map.of("sheetName", sheetName, "tableFormat", "html", "mergedRegions", mergedRegions.size())
                        ));
                    }
                    continue;
                }
                order = appendRegularSheetBlocks(sheet, formatter, cfg, new SheetBlockTarget(blocks, s + 1, sheetName, order));
            }
        }
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), sheetCount,
                Map.of("sheetCount", sheetCount, "mergedRegions", mergedRegionTotal), blocks);
    }

    /** 规整工作表分片追加上下文（保持方法参数 ≤ 4）。 */
    private record SheetBlockTarget(List<DocumentBlock> blocks, int pageNo, String sheetName, int startOrder) {}

    /**
     * 按行组分片提取无合并单元格的规整工作表，并支持表头自动复写。
     *
     * @param sheet     目标 Excel 工作表
     * @param formatter 单元格值格式化器
     * @param cfg       知识库入库解析配置
     * @param target    分片块追加目标上下文
     * @return 追加完成后的下一个文档块顺序编号
     */
    private int appendRegularSheetBlocks(Sheet sheet, DataFormatter formatter, KbIngestionConfig cfg, SheetBlockTarget target) {
        int order = target.startOrder();
        List<String> path = List.of(target.sheetName());
        List<List<String>> allRows = extractSheetRows(sheet, formatter);
        if (allRows.isEmpty()) {
            return order;
        }
        int maxCols = allRows.stream().mapToInt(List::size).max().orElse(0);
        List<String> headers = StructuredParserSupport.normalizeRowWidth(allRows.getFirst(), maxCols);
        List<List<String>> dataRows = allRows.size() > 1 ? allRows.subList(1, allRows.size()) : List.of();
        if (dataRows.isEmpty()) {
            StructuredParserSupport.TableExtraction single = StructuredParserSupport.buildMarkdownTable(List.of(headers));
            target.blocks().add(new DocumentBlock(
                    order++, BlockType.TABLE, 0, path, target.pageNo(), single.markdown(), headers,
                    Map.of("sheetName", target.sheetName())
            ));
            return order;
        }

        int groupSize = cfg.resolvedMaxTableRowsPerChunk();
        for (int start = 0; start < dataRows.size(); start += groupSize) {
            int end = Math.min(dataRows.size(), start + groupSize);
            List<List<String>> slice = new ArrayList<>();
            if (cfg.tableHeaderPreserved() || start == 0) {
                slice.add(headers);
            }
            for (int r = start; r < end; r++) {
                slice.add(StructuredParserSupport.normalizeRowWidth(dataRows.get(r), maxCols));
            }
            StructuredParserSupport.TableExtraction tableExt = StructuredParserSupport.buildMarkdownTable(slice);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("sheetName", target.sheetName());
            extra.put("rowRange", (start + 2) + "-" + (end + 1));
            target.blocks().add(new DocumentBlock(
                    order++, BlockType.TABLE, 0, path, target.pageNo(), tableExt.markdown(), headers, extra
            ));
        }
        return order;
    }

    /**
     * 提取含合并单元格的工作表并保留精确 {@code rowspan}/{@code colspan} 结构。
     *
     * @param sheet         目标 Excel 工作表
     * @param formatter     单元格值格式化器
     * @param mergedRegions 工作表中的合并单元格区域列表
     * @return 结构化表格提取结果
     */
    private StructuredParserSupport.TableExtraction extractMergedSheetTable(
            Sheet sheet, DataFormatter formatter, List<CellRangeAddress> mergedRegions) {
        int firstRow = sheet.getFirstRowNum();
        int lastRow = sheet.getLastRowNum();
        if (firstRow < 0 || lastRow < firstRow) {
            return new StructuredParserSupport.TableExtraction("", List.of(), false);
        }
        int maxCols = 0;
        for (int r = firstRow; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (row != null) {
                maxCols = Math.max(maxCols, row.getLastCellNum());
            }
        }
        for (CellRangeAddress region : mergedRegions) {
            maxCols = Math.max(maxCols, region.getLastColumn() + 1);
        }

        List<List<StructuredParserSupport.TableCellData>> structuredRows = new ArrayList<>();
        for (int r = firstRow; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            List<StructuredParserSupport.TableCellData> rowCells = new ArrayList<>();
            boolean hasAny = false;
            for (int c = 0; c < maxCols; c++) {
                CellRangeAddress region = findMergedRegion(mergedRegions, r, c);
                if (region != null && (r != region.getFirstRow() || c != region.getFirstColumn())) {
                    continue;
                }
                int rowSpan = region != null ? (region.getLastRow() - region.getFirstRow() + 1) : 1;
                int colSpan = region != null ? (region.getLastColumn() - region.getFirstColumn() + 1) : 1;
                Cell cell = row != null ? row.getCell(c) : null;
                String val = cell != null ? formatter.formatCellValue(cell).trim() : "";
                if (!val.isEmpty()) {
                    hasAny = true;
                }
                rowCells.add(new StructuredParserSupport.TableCellData(val, rowSpan, colSpan, r == firstRow));
            }
            if (hasAny || !rowCells.isEmpty()) {
                structuredRows.add(rowCells);
            }
        }
        return StructuredParserSupport.buildStructuredTable(structuredRows);
    }

    /**
     * 查找覆盖指定行列坐标的合并区域。
     *
     * @param regions 工作表合并单元格区域列表
     * @param row     目标行索引（0-based）
     * @param col     目标列索引（0-based）
     * @return 覆盖该坐标的合并区域；不在任何合并区域内时返回 {@code null}
     */
    private CellRangeAddress findMergedRegion(List<CellRangeAddress> regions, int row, int col) {
        for (CellRangeAddress region : regions) {
            if (region.isInRange(row, col)) {
                return region;
            }
        }
        return null;
    }

    /**
     * 提取单个工作表中的所有非空单元格行。
     *
     * @param sheet     目标 Excel 工作表
     * @param formatter 单元格值格式化器
     * @return 清洗后的非空二维单元格文本行列表
     */
    private List<List<String>> extractSheetRows(Sheet sheet, DataFormatter formatter) {
        List<List<String>> allRows = new ArrayList<>();
        for (Row row : sheet) {
            int lastCellNum = Math.max(row.getLastCellNum(), 0);
            List<String> values = new ArrayList<>(lastCellNum);
            boolean hasValue = false;
            for (int c = 0; c < lastCellNum; c++) {
                Cell cell = row.getCell(c);
                String val = cell != null ? StructuredParserSupport.sanitizeTableCell(formatter.formatCellValue(cell)) : "";
                if (!val.isEmpty()) {
                    hasValue = true;
                }
                values.add(val);
            }
            if (hasValue) {
                allRows.add(values);
            }
        }
        return allRows;
    }
}
