package com.cudx.cloud.retrieval.parser;

import com.cudx.cloud.retrieval.chunker.ChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.ParentChildChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.StructureAwareChunkingStrategy;
import com.cudx.cloud.retrieval.enricher.BreadcrumbPrefixEnricher;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.tokenizer.IcuMultilingualTokenizer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 结构化文档解析、表格表头保护、上下文增强与父子解耦切块单元测试。
 */
class StructuredParsingAndChunkingTest {

    private final IcuMultilingualTokenizer tokenizer = new IcuMultilingualTokenizer();
    private final LocalStructuredDocumentParser parser = new LocalStructuredDocumentParser();
    private final StructureAwareChunkingStrategy structureChunker = new StructureAwareChunkingStrategy(tokenizer);
    private final ParentChildChunkingStrategy parentChildChunker = new ParentChildChunkingStrategy(structureChunker, tokenizer);
    private final BreadcrumbPrefixEnricher prefixEnricher = new BreadcrumbPrefixEnricher(tokenizer);

    @Test
    void shouldPreserveDocxBodyElementOrderBetweenParagraphsAndTable() throws Exception {
        byte[] docxBytes;
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph h1 = doc.createParagraph();
            h1.setStyle("Heading1");
            h1.createRun().setText("差旅报销制度");

            XWPFParagraph p1 = doc.createParagraph();
            p1.createRun().setText("第一段：住宿费标准见下表。");

            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("城市等级");
            table.getRow(0).getCell(1).setText("上限(元/晚)");
            table.getRow(1).getCell(0).setText("一线城市");
            table.getRow(1).getCell(1).setText("800");

            XWPFParagraph p2 = doc.createParagraph();
            p2.createRun().setText("第二段：超标部分需部门负责人审批。");

            doc.write(out);
            docxBytes = out.toByteArray();
        }

        ParsedDocument parsed = parser.parse(new DocumentParser.ParseInput(
                "policy.docx", "docx", docxBytes, KbIngestionConfig.defaults()
        ));

        List<DocumentBlock> blocks = parsed.blocks();
        assertThat(blocks).hasSize(4);
        assertThat(blocks.get(0).type()).isEqualTo(BlockType.HEADING);
        assertThat(blocks.get(1).type()).isEqualTo(BlockType.PARAGRAPH);
        assertThat(blocks.get(2).type()).isEqualTo(BlockType.TABLE);
        assertThat(blocks.get(2).tableHeaders()).containsExactly("城市等级", "上限(元/晚)");
        assertThat(blocks.get(2).headingPath()).containsExactly("差旅报销制度");
        assertThat(blocks.get(3).type()).isEqualTo(BlockType.PARAGRAPH);
    }

    @Test
    void shouldRepeatTableHeaderAcrossSplitExcelChunks() throws Exception {
        byte[] xlsxBytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("预算明细");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("项目编码");
            header.createCell(1).setCellValue("预算金额");
            for (int i = 1; i <= 40; i++) {
                Row row = sheet.createRow(i);
                row.createCell(0).setCellValue("PRJ-" + i);
                row.createCell(1).setCellValue(i * 1000);
            }
            wb.write(out);
            xlsxBytes = out.toByteArray();
        }

        ParsedDocument parsed = parser.parse(new DocumentParser.ParseInput(
                "budget.xlsx", "xlsx", xlsxBytes, KbIngestionConfig.defaults()
        ));

        List<DocumentBlock> tableBlocks = parsed.blocks().stream()
                .filter(b -> b.type() == BlockType.TABLE)
                .toList();
        assertThat(tableBlocks).hasSizeGreaterThanOrEqualTo(2);
        for (DocumentBlock tb : tableBlocks) {
            assertThat(tb.content()).startsWith("| 项目编码 | 预算金额 |");
        }
    }

    @Test
    void shouldEnrichIndexContentWhileKeepingDisplayContentCleanAndSupportParentChild() throws Exception {
        String md = """
                # 架构规范
                ## 数据库约束
                严禁使用物理外键，所有主键统一采用时间有序 UUIDv7 生成策略。

                ```java
                UUID id = UuidV7Util.nextId();
                ```

                在异步状态回写与多方并发写同一行数据时，必须采用局部字段定向更新以防止并发覆盖。
                """;
        ParsedDocument parsed = parser.parse(new DocumentParser.ParseInput(
                "guide.md", "md", md.getBytes(StandardCharsets.UTF_8), KbIngestionConfig.defaults()
        ));

        List<ChunkDraft> standardDrafts = structureChunker.chunk(parsed, new ChunkingStrategy.ChunkOptions(
                ChunkStrategy.RECURSIVE, 500, 50, null, KbIngestionConfig.defaults()
        ));
        List<ChunkDraft> enriched = prefixEnricher.enrich(parsed, standardDrafts, KbIngestionConfig.defaults());

        assertThat(enriched).isNotEmpty();
        ChunkDraft first = enriched.getFirst();
        assertThat(first.content()).doesNotContain("【文档：guide.md");
        assertThat(first.effectiveIndexContent())
                .contains("文档：guide.md")
                .contains("章节：架构规范 > 数据库约束");

        List<ChunkDraft> pcDrafts = parentChildChunker.chunk(parsed, new ChunkingStrategy.ChunkOptions(
                ChunkStrategy.PARENT_CHILD, 400, 40, null, KbIngestionConfig.defaults()
        ));
        assertThat(pcDrafts.stream().filter(d -> d.chunkType() == ChunkType.PARENT)).isNotEmpty();
        assertThat(pcDrafts.stream().filter(d -> d.chunkType() == ChunkType.CHILD)).isNotEmpty();
    }

    @Test
    void shouldStripNulControlCharactersDuringParsing() throws Exception {
        String dirtyText = "第一段正文\u0000包含非法空字节\u0007与控制符\n\n第二段正常内容";
        ParsedDocument parsed = parser.parse(new DocumentParser.ParseInput(
                "dirty.txt", "txt", dirtyText.getBytes(StandardCharsets.UTF_8), KbIngestionConfig.defaults()
        ));

        assertThat(parsed.blocks()).hasSize(2);
        assertThat(parsed.blocks().getFirst().content())
                .doesNotContain("\u0000")
                .doesNotContain("\u0007")
                .contains("第一段正文包含非法空字节与控制符");
    }

    @Test
    void shouldReorderTwoColumnPdfByReadingOrder() throws Exception {
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                writePdfLine(cs, font, 120f, 780f, "Spanning Paper Title Across Both Columns");
                for (int i = 1; i <= 6; i++) {
                    float y = 730f - i * 24f;
                    writePdfLine(cs, font, 50f, y, "LEFT_COL_LINE_" + i + " alpha content");
                    writePdfLine(cs, font, 330f, y, "RIGHT_COL_LINE_" + i + " beta content");
                }
            }
            doc.save(out);
            pdfBytes = out.toByteArray();
        }

        ParsedDocument parsed = parser.parse(new DocumentParser.ParseInput(
                "two_col.pdf", "pdf", pdfBytes, KbIngestionConfig.defaults()
        ));

        assertThat(parsed.docMetadata().get("twoColumnPages")).isEqualTo(1);
        String combined = parsed.blocks().stream()
                .map(DocumentBlock::content)
                .reduce("", (a, b) -> a + "\n" + b);
        int titleIdx = combined.indexOf("Spanning Paper Title");
        int leftLastIdx = combined.indexOf("LEFT_COL_LINE_6");
        int rightFirstIdx = combined.indexOf("RIGHT_COL_LINE_1");
        assertThat(titleIdx).isGreaterThanOrEqualTo(0);
        assertThat(leftLastIdx).isGreaterThan(titleIdx);
        assertThat(rightFirstIdx).isGreaterThan(leftLastIdx);
    }

    @Test
    void shouldStripAlternatingOddEvenPdfHeaders() throws Exception {
        byte[] pdfBytes;
        String[] pageBodies = {
                "Introduction to neural information retrieval and dense vector search.",
                "Experimental setup using multilingual academic benchmarks and evaluation.",
                "Quantitative ablation study comparing hybrid fusion and reranking latency.",
                "Conclusion and future directions for enterprise document understanding."
        };
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int p = 1; p <= 4; p++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    String header = (p % 2 == 1)
                            ? "Journal of Artificial Intelligence Page " + p
                            : "Author Running Header " + p;
                    writePdfLine(cs, font, 50f, 800f, header);
                    writePdfLine(cs, font, 50f, 700f, pageBodies[p - 1]);
                }
            }
            doc.save(out);
            pdfBytes = out.toByteArray();
        }

        ParsedDocument parsed = parser.parse(new DocumentParser.ParseInput(
                "alternating_header.pdf", "pdf", pdfBytes, KbIngestionConfig.defaults()
        ));

        String combined = parsed.blocks().stream()
                .map(DocumentBlock::content)
                .reduce("", (a, b) -> a + "\n" + b);
        assertThat(combined)
                .doesNotContain("Journal of Artificial Intelligence")
                .doesNotContain("Author Running Header")
                .contains("Introduction to neural information retrieval")
                .contains("Conclusion and future directions");
    }

    private void writePdfLine(PDPageContentStream cs, PDType1Font font, float x, float y, String text)
            throws Exception {
        cs.beginText();
        cs.setFont(font, 10f);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }

    @Test
    void shouldPreserveMergedCellsInDocxAndXlsxAndHtmlAsStructuredHtmlTable() throws Exception {
        // 1. Word 复杂合并表格（含 gridSpan=2 跨列 + vMerge 跨行）
        byte[] docxBytes;
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFTable table = doc.createTable(3, 3);
            XWPFTableCell r0c0 = table.getRow(0).getCell(0);
            r0c0.setText("区域");
            XWPFTableCell r0c1 = table.getRow(0).getCell(1);
            r0c1.setText("2026年业绩");
            r0c1.getCTTc().addNewTcPr().addNewGridSpan().setVal(BigInteger.TWO);
            table.getRow(0).removeCell(2);

            XWPFTableCell r1c0 = table.getRow(1).getCell(0);
            r1c0.setText("华东区");
            CTTcPr r1c0Pr = r1c0.getCTTc().addNewTcPr();
            r1c0Pr.addNewVMerge().setVal(STMerge.RESTART);
            table.getRow(1).getCell(1).setText("Q1: 1200万");
            table.getRow(1).getCell(2).setText("达成率 105%");

            XWPFTableCell r2c0 = table.getRow(2).getCell(0);
            r2c0.getCTTc().addNewTcPr().addNewVMerge().setVal(STMerge.CONTINUE);
            table.getRow(2).getCell(1).setText("Q2: 1500万");
            table.getRow(2).getCell(2).setText("达成率 112%");

            doc.write(out);
            docxBytes = out.toByteArray();
        }
        ParsedDocument docxParsed = parser.parse(new DocumentParser.ParseInput(
                "merged_report.docx", "docx", docxBytes, KbIngestionConfig.defaults()
        ));
        DocumentBlock docxTable = docxParsed.blocks().stream()
                .filter(b -> b.type() == BlockType.TABLE).findFirst().orElseThrow();
        assertThat(docxTable.content())
                .contains("<table>")
                .contains("colspan=\"2\"")
                .contains("rowspan=\"2\"")
                .contains("华东区")
                .contains("Q2: 1500万");

        // 2. Excel 合并单元格工作表
        byte[] xlsxBytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("成本汇总");
            Row r0 = sheet.createRow(0);
            r0.createCell(0).setCellValue("部门");
            r0.createCell(1).setCellValue("年度预算汇总");
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 1, 2));
            Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("研发中心");
            r1.createCell(1).setCellValue("人力 500万");
            r1.createCell(2).setCellValue("算力 300万");
            wb.write(out);
            xlsxBytes = out.toByteArray();
        }
        ParsedDocument xlsxParsed = parser.parse(new DocumentParser.ParseInput(
                "merged_budget.xlsx", "xlsx", xlsxBytes, KbIngestionConfig.defaults()
        ));
        DocumentBlock xlsxTable = xlsxParsed.blocks().stream()
                .filter(b -> b.type() == BlockType.TABLE).findFirst().orElseThrow();
        assertThat(xlsxTable.content())
                .contains("<table>")
                .contains("colspan=\"2\"")
                .contains("年度预算汇总")
                .contains("算力 300万");

        // 3. HTML 图文混排 + 合并表格
        String html = """
                <html><body>
                  <h1>系统架构说明</h1>
                  <figure>
                    <img src="arch.png" alt="检索管线拓扑图" />
                    <figcaption>图1：多路召回与精排架构</figcaption>
                  </figure>
                  <table>
                    <tr><th rowspan="2">模块</th><th colspan="2">延迟指标</th></tr>
                    <tr><td>P50</td><td>P95</td></tr>
                    <tr><td>混合检索</td><td>49ms</td><td>85ms</td></tr>
                  </table>
                </body></html>
                """;
        ParsedDocument htmlParsed = parser.parse(new DocumentParser.ParseInput(
                "arch.html", "html", html.getBytes(StandardCharsets.UTF_8), KbIngestionConfig.defaults()
        ));
        String htmlAll = htmlParsed.toPlainText();
        assertThat(htmlAll)
                .contains("[图片：检索管线拓扑图 - 图1：多路召回与精排架构]")
                .contains("rowspan=\"2\"")
                .contains("colspan=\"2\"");
    }
}
