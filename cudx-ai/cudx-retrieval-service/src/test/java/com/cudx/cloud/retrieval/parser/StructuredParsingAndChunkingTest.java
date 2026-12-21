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
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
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
}
