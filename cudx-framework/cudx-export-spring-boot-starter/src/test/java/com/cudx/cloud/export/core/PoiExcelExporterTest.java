package com.cudx.cloud.export.core;

import com.cudx.cloud.export.annotation.ExportColumn;
import com.cudx.cloud.export.config.CudxExportProperties;
import com.cudx.cloud.export.constant.ExportConstants;
import com.cudx.cloud.export.model.ExportColumnDef;
import com.cudx.cloud.export.model.ExportFile;
import com.cudx.cloud.export.model.ExportSheetSpec;
import com.cudx.cloud.export.web.ExportResponseHelper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PoiExcelExporter} 与 {@link ExportColumnResolver} 单元测试。
 */
class PoiExcelExporterTest {

    /**
     * 测试用 Java 21 Record 导出模型。
     */
    private record AuditRowRecord(
            @ExportColumn(title = "操作人", order = 2) String actor,
            @ExportColumn(title = "序号", order = 1, width = 12) Long seqNo,
            @ExportColumn(title = "是否拦截", order = 3, trueText = "已拦截", falseText = "放行") Boolean blocked,
            @ExportColumn(title = "费用", order = 4) BigDecimal cost,
            @ExportColumn(title = "备注", order = 5, defaultValue = "-") String note,
            @ExportColumn(title = "时间", order = 6) OffsetDateTime createdAt
    ) {
    }

    /**
     * 测试用普通 POJO 父类。
     */
    private static class BasePojo {
        @ExportColumn(title = "ID", order = 1)
        private final String id;

        BasePojo(String id) {
            this.id = id;
        }
    }

    /**
     * 测试用普通 POJO 子类。
     */
    private static class ChildPojo extends BasePojo {
        @ExportColumn(title = "名称", order = 2)
        private final String name;

        ChildPojo(String id, String name) {
            super(id);
            this.name = name;
        }
    }

    @Test
    void shouldExportJavaRecordWithOrderBannerAndFormulaSanitization() throws Exception {
        CudxExportProperties props = new CudxExportProperties();
        PoiExcelExporter exporter = new PoiExcelExporter(props);

        OffsetDateTime ts = OffsetDateTime.of(2026, 12, 24, 10, 30, 0, 0, ZoneOffset.ofHours(8));
        List<AuditRowRecord> rows = List.of(
                new AuditRowRecord("=cmd|' /C calc'!A0", 1L, true, new BigDecimal("1.25"), null, ts),
                new AuditRowRecord("alice", 2L, false, new BigDecimal("0.50"), "正常记录", ts)
        );

        byte[] bytes = exporter.export(AuditRowRecord.class, rows, "审计记录", "内部机密 | 导出人: admin");
        assertTrue(bytes.length > 0);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = wb.getSheet("审计记录");
            assertNotNull(sheet);
            // 第 0 行为顶部横幅，第 1 行为表头
            assertEquals("内部机密 | 导出人: admin", sheet.getRow(0).getCell(0).getStringCellValue());
            Row header = sheet.getRow(1);
            assertEquals("序号", header.getCell(0).getStringCellValue());
            assertEquals("操作人", header.getCell(1).getStringCellValue());
            assertEquals("是否拦截", header.getCell(2).getStringCellValue());
            assertEquals("费用", header.getCell(3).getStringCellValue());
            assertEquals("备注", header.getCell(4).getStringCellValue());
            assertEquals("时间", header.getCell(5).getStringCellValue());

            Row firstData = sheet.getRow(2);
            assertEquals(1.0, firstData.getCell(0).getNumericCellValue());
            // 公式注入已转义
            assertEquals("'=cmd|' /C calc'!A0", firstData.getCell(1).getStringCellValue());
            assertEquals("已拦截", firstData.getCell(2).getStringCellValue());
            assertEquals(1.25, firstData.getCell(3).getNumericCellValue(), 0.0001);
            assertEquals("-", firstData.getCell(4).getStringCellValue());
            assertEquals("2026-12-24 10:30:00", firstData.getCell(5).getStringCellValue());
        }
    }

    @Test
    void shouldExportInheritedPojoFields() throws Exception {
        PoiExcelExporter exporter = new PoiExcelExporter(new CudxExportProperties());
        byte[] bytes = exporter.export(ChildPojo.class, List.of(new ChildPojo("u-1", "张三")));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = wb.getSheetAt(0);
            assertEquals("ID", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("名称", sheet.getRow(0).getCell(1).getStringCellValue());
            assertEquals("u-1", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals("张三", sheet.getRow(1).getCell(1).getStringCellValue());
        }
    }

    @Test
    void shouldExportMultiSheetAndBuildHttpResponse() throws Exception {
        PoiExcelExporter exporter = new PoiExcelExporter(new CudxExportProperties());
        ExportSheetSpec<String> sheet1 = ExportSheetSpec.of(
                "SheetA",
                List.of(ExportColumnDef.of("名称", s -> s)),
                List.of("alpha", "beta")
        );
        ExportSheetSpec<Integer> sheet2 = ExportSheetSpec.of(
                "SheetB",
                List.of(ExportColumnDef.of("数量", 15, n -> n)),
                List.of(10, 20)
        );

        byte[] multiBytes = exporter.exportSheets(List.of(sheet1, sheet2));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(multiBytes))) {
            assertEquals(2, wb.getNumberOfSheets());
            assertEquals("alpha", wb.getSheet("SheetA").getRow(1).getCell(0).getStringCellValue());
            assertEquals(20.0, wb.getSheet("SheetB").getRow(2).getCell(0).getNumericCellValue());
        }

        ExportFile file = exporter.exportFile("demo-report", sheet1);
        assertTrue(file.filename().startsWith("demo-report-"));
        assertTrue(file.filename().endsWith(ExportConstants.XLSX_EXTENSION));
        assertEquals(ExportConstants.XLSX_CONTENT_TYPE, file.contentType());

        ResponseEntity<byte[]> response = ExportResponseHelper.toResponseEntity(file);
        assertEquals(200, response.getStatusCode().value());
        assertEquals(ExportConstants.XLSX_CONTENT_TYPE, response.getHeaders().getContentType().toString());
        assertNotNull(response.getHeaders().getContentDisposition().getFilename());
    }

    @Test
    void shouldRejectWhenRowCountExceedsLimit() {
        CudxExportProperties props = new CudxExportProperties();
        props.setMaxRowsPerSheet(1);
        PoiExcelExporter exporter = new PoiExcelExporter(props);

        ExportSheetSpec<String> spec = ExportSheetSpec.of(
                "Overflow",
                List.of(ExportColumnDef.of("值", s -> s)),
                List.of("row1", "row2")
        );
        assertThrows(IllegalArgumentException.class, () -> exporter.exportSheet(spec));
    }
}
