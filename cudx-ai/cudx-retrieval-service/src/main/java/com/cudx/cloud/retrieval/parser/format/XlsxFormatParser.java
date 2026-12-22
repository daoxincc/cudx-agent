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
 * 按工作表提取表格数据并自动识别表头，大表按固定行组切分并自动复写表头。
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

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(ctx.bytes()))) {
            sheetCount = workbook.getNumberOfSheets();
            for (int s = 0; s < sheetCount; s++) {
                Sheet sheet = workbook.getSheetAt(s);
                String sheetName = sheet.getSheetName() != null ? sheet.getSheetName().trim() : ("Sheet" + (s + 1));
                List<String> path = List.of(sheetName);
                blocks.add(new DocumentBlock(
                        order++, BlockType.HEADING, 2, path, s + 1, "## " + sheetName, List.of(), Map.of("sheetName", sheetName)
                ));

                List<List<String>> allRows = extractSheetRows(sheet, formatter);
                if (allRows.isEmpty()) {
                    continue;
                }
                int maxCols = allRows.stream().mapToInt(List::size).max().orElse(0);
                List<String> headers = StructuredParserSupport.normalizeRowWidth(allRows.getFirst(), maxCols);
                List<List<String>> dataRows = allRows.size() > 1 ? allRows.subList(1, allRows.size()) : List.of();
                if (dataRows.isEmpty()) {
                    StructuredParserSupport.TableExtraction single = StructuredParserSupport.buildMarkdownTable(List.of(headers));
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
                        slice.add(StructuredParserSupport.normalizeRowWidth(dataRows.get(r), maxCols));
                    }
                    StructuredParserSupport.TableExtraction tableExt = StructuredParserSupport.buildMarkdownTable(slice);
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("sheetName", sheetName);
                    extra.put("rowRange", (start + 2) + "-" + (end + 1));
                    blocks.add(new DocumentBlock(
                            order++, BlockType.TABLE, 0, path, s + 1, tableExt.markdown(), headers, extra
                    ));
                }
            }
        }
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), sheetCount,
                Map.of("sheetCount", sheetCount), blocks);
    }

    /** 提取单个工作表中的所有非空单元格行。 */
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
