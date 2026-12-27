package com.cudx.cloud.retrieval.parser;

import com.cudx.cloud.retrieval.client.VisionModelClient;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.enums.ParseMode;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.parser.format.PdfFormatParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PDF 原生表格提取（有线网格表、合并单元格表、无线三线表）与多模态视觉解析（VLM）单元测试。
 */
class PdfTableAndVisionParserTest {

    private final LocalStructuredDocumentParser localParser = new LocalStructuredDocumentParser();
    private final PdfFormatParser pdfFormatParser = new PdfFormatParser();

    @Test
    void shouldExtractRuledPdfTableInReadingOrderWithoutDuplicatingText() throws Exception {
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                writeText(cs, font, 50f, 760f, "Section 1: Quarterly Revenue Overview");

                // 绘制 3 行 x 3 列有框线表格（PDF 坐标系 Y 向上递增：top=710, rowH=25 -> y=710,685,660,635）
                float[] xs = {50f, 200f, 350f, 500f};
                float[] ys = {710f, 685f, 660f, 635f};
                for (float y : ys) {
                    drawLine(cs, xs[0], y, xs[3], y);
                }
                for (float x : xs) {
                    drawLine(cs, x, ys[0], x, ys[3]);
                }
                writeText(cs, font, 60f, 694f, "Quarter");
                writeText(cs, font, 210f, 694f, "Revenue");
                writeText(cs, font, 360f, 694f, "Growth");

                writeText(cs, font, 60f, 669f, "Q1-2026");
                writeText(cs, font, 210f, 669f, "120M");
                writeText(cs, font, 360f, 669f, "12.5%");

                writeText(cs, font, 60f, 644f, "Q2-2026");
                writeText(cs, font, 210f, 644f, "148M");
                writeText(cs, font, 360f, 644f, "23.3%");

                writeText(cs, font, 50f, 590f, "Conclusion: Strong growth across all regions.");
            }
            doc.save(out);
            pdfBytes = out.toByteArray();
        }

        ParsedDocument parsed = localParser.parse(new DocumentParser.ParseInput(
                "ruled_table.pdf", "pdf", pdfBytes, KbIngestionConfig.defaults()
        ));

        assertThat(parsed.docMetadata().get("tablesExtracted")).isEqualTo(1);
        List<DocumentBlock> blocks = parsed.blocks();
        assertThat(blocks).hasSize(3);
        assertThat(blocks.get(0).type()).isEqualTo(BlockType.PARAGRAPH);
        assertThat(blocks.get(0).content()).contains("Section 1: Quarterly Revenue Overview");

        assertThat(blocks.get(1).type()).isEqualTo(BlockType.TABLE);
        assertThat(blocks.get(1).tableHeaders()).containsExactly("Quarter", "Revenue", "Growth");
        assertThat(blocks.get(1).content())
                .contains("| Quarter | Revenue | Growth |")
                .contains("| Q1-2026 | 120M | 12.5% |")
                .contains("| Q2-2026 | 148M | 23.3% |");

        assertThat(blocks.get(2).type()).isEqualTo(BlockType.PARAGRAPH);
        assertThat(blocks.get(2).content())
                .contains("Conclusion: Strong growth across all regions.")
                .doesNotContain("Q1-2026");
    }

    @Test
    void shouldPreserveColSpanMergedCellsInRuledPdfTable() throws Exception {
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                float[] xs = {50f, 180f, 340f, 500f};
                float[] ys = {700f, 675f, 650f, 625f};
                // 全部 4 条水平线
                for (float y : ys) {
                    drawLine(cs, xs[0], y, xs[3], y);
                }
                // 外边框左右竖线 + 第 1 条内竖线贯穿全部 3 行
                drawLine(cs, xs[0], ys[0], xs[0], ys[3]);
                drawLine(cs, xs[1], ys[0], xs[1], ys[3]);
                drawLine(cs, xs[3], ys[0], xs[3], ys[3]);
                // 第 2 条内竖线（x=340）仅在第 2、3 行绘制，第 1 行缺失 -> 表头第 2 列 colspan=2
                drawLine(cs, xs[2], ys[1], xs[2], ys[3]);

                writeText(cs, font, 60f, 684f, "Region");
                writeText(cs, font, 250f, 684f, "FY2026 Metrics");
                writeText(cs, font, 60f, 659f, "East");
                writeText(cs, font, 190f, 659f, "1200");
                writeText(cs, font, 350f, 659f, "105%");
                writeText(cs, font, 60f, 634f, "West");
                writeText(cs, font, 190f, 634f, "980");
                writeText(cs, font, 350f, 634f, "98%");
            }
            doc.save(out);
            pdfBytes = out.toByteArray();
        }

        ParsedDocument parsed = localParser.parse(new DocumentParser.ParseInput(
                "merged_pdf.pdf", "pdf", pdfBytes, KbIngestionConfig.defaults()
        ));

        DocumentBlock tableBlock = parsed.blocks().stream()
                .filter(b -> b.type() == BlockType.TABLE)
                .findFirst()
                .orElseThrow();
        assertThat(tableBlock.content())
                .contains("<table>")
                .contains("colspan=\"2\"")
                .contains("FY2026 Metrics")
                .contains("105%");
    }

    @Test
    void shouldExtractBorderlessAlignedPdfTableWithoutMisclassifyingAsTwoColumn() throws Exception {
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                writeText(cs, font, 50f, 760f, "Service Latency Benchmark Summary");
                // 三线表风格（无竖线，仅顶部/表头下/底部水平线 + 3 列对齐文本）
                drawLine(cs, 50f, 735f, 480f, 735f);
                drawLine(cs, 50f, 715f, 480f, 715f);
                drawLine(cs, 50f, 650f, 480f, 650f);

                writeText(cs, font, 60f, 721f, "Service");
                writeText(cs, font, 230f, 721f, "P50");
                writeText(cs, font, 370f, 721f, "P95");

                writeText(cs, font, 60f, 698f, "Gateway");
                writeText(cs, font, 230f, 698f, "12ms");
                writeText(cs, font, 370f, 698f, "28ms");

                writeText(cs, font, 60f, 678f, "Retrieval");
                writeText(cs, font, 230f, 678f, "49ms");
                writeText(cs, font, 370f, 678f, "85ms");

                writeText(cs, font, 60f, 658f, "Reranker");
                writeText(cs, font, 230f, 658f, "110ms");
                writeText(cs, font, 370f, 658f, "195ms");
            }
            doc.save(out);
            pdfBytes = out.toByteArray();
        }

        ParsedDocument parsed = localParser.parse(new DocumentParser.ParseInput(
                "three_line_table.pdf", "pdf", pdfBytes, KbIngestionConfig.defaults()
        ));

        assertThat(parsed.docMetadata().get("twoColumnPages")).isEqualTo(0);
        DocumentBlock tableBlock = parsed.blocks().stream()
                .filter(b -> b.type() == BlockType.TABLE)
                .findFirst()
                .orElseThrow();
        assertThat(tableBlock.tableHeaders()).containsExactly("Service", "P50", "P95");
        assertThat(tableBlock.content())
                .contains("| Gateway | 12ms | 28ms |")
                .contains("| Retrieval | 49ms | 85ms |")
                .contains("| Reranker | 110ms | 195ms |");
    }

    @Test
    void shouldInvokeVisionOnlyOnChartPageInAutoModeAndParseChartAndTableBlocks() throws Exception {
        byte[] pdfBytes = createTwoPagePdfWithChartOnPage2();
        VisionModelClient mockVisionClient = Mockito.mock(VisionModelClient.class);
        when(mockVisionClient.isAvailable(null, "default")).thenReturn(true);
        when(mockVisionClient.parsePdfPageImage(any(byte[].class), eq(2), eq(null), eq("default")))
                .thenReturn(Optional.of("""
                        ## 2026 Sales Trend

                        [图表：季度销售额柱状图] Q1 为 120M，Q2 为 148M，Q3 达到 180M，整体环比持续增长。

                        | Quarter | Sales |
                        | --- | --- |
                        | Q1 | 120M |
                        | Q2 | 148M |
                        """));

        VisionPdfDocumentParser visionParser = new VisionPdfDocumentParser(pdfFormatParser, mockVisionClient, 96f, 10);
        KbIngestionConfig autoCfg = new KbIngestionConfig(ParseMode.AUTO.name(), true, true, true, null);

        ParsedDocument parsed = visionParser.parse(new DocumentParser.ParseInput(
                "report_with_chart.pdf", "pdf", pdfBytes, autoCfg, "default"
        ));

        // 仅第 2 页包含大尺寸图表位图，第 1 页纯文本不应调用 VLM
        verify(mockVisionClient, times(1)).parsePdfPageImage(any(byte[].class), eq(2), eq(null), eq("default"));
        verify(mockVisionClient, times(0)).parsePdfPageImage(any(byte[].class), eq(1), any(), any());

        assertThat(parsed.docMetadata().get("visionPages")).isEqualTo(1);
        assertThat(parsed.docMetadata().get("visionFallbackPages")).isEqualTo(0);
        assertThat(parsed.blocks().stream().filter(b -> b.pageNo() == 1 && b.type() == BlockType.PARAGRAPH))
                .anyMatch(b -> b.content().contains("Plain text introduction page"));
        assertThat(parsed.blocks().stream().filter(b -> b.pageNo() == 2 && b.type() == BlockType.IMAGE_DESC))
                .anyMatch(b -> b.content().contains("季度销售额柱状图"));
        assertThat(parsed.blocks().stream().filter(b -> b.pageNo() == 2 && b.type() == BlockType.TABLE))
                .anyMatch(b -> b.content().contains("| Q2 | 148M |"));
    }

    @Test
    void shouldFallbackGracefullyToLocalParserWhenVisionCallFails() throws Exception {
        byte[] pdfBytes = createTwoPagePdfWithChartOnPage2();
        VisionModelClient mockVisionClient = Mockito.mock(VisionModelClient.class);
        when(mockVisionClient.isAvailable(null, "default")).thenReturn(true);
        when(mockVisionClient.parsePdfPageImage(any(byte[].class), anyInt(), any(), any()))
                .thenReturn(Optional.empty());

        VisionPdfDocumentParser visionParser = new VisionPdfDocumentParser(pdfFormatParser, mockVisionClient, 96f, 10);
        KbIngestionConfig autoCfg = new KbIngestionConfig(ParseMode.AUTO.name(), true, true, true, null);

        ParsedDocument parsed = visionParser.parse(new DocumentParser.ParseInput(
                "fallback_chart.pdf", "pdf", pdfBytes, autoCfg, "default"
        ));

        assertThat(parsed.docMetadata().get("visionPages")).isEqualTo(0);
        assertThat(parsed.docMetadata().get("visionFallbackPages")).isEqualTo(1);
        assertThat(parsed.toPlainText())
                .contains("Plain text introduction page")
                .contains("Figure 1: Quarterly Bar Chart Caption");
    }

    /** 构造 2 页 PDF：第 1 页纯文本，第 2 页包含显著尺寸的内嵌柱状图位图与图注。 */
    private byte[] createTwoPagePdfWithChartOnPage2() throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

            PDPage p1 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                writeText(cs, font, 50f, 750f, "Plain text introduction page without any charts or images.");
            }

            PDPage p2 = new PDPage(PDRectangle.A4);
            doc.addPage(p2);
            BufferedImage chartImg = new BufferedImage(320, 200, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = chartImg.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 320, 200);
            g.setColor(Color.BLUE);
            g.fillRect(40, 100, 40, 80);
            g.fillRect(120, 60, 40, 120);
            g.fillRect(200, 30, 40, 150);
            g.dispose();
            PDImageXObject pdImg = LosslessFactory.createFromImage(doc, chartImg);

            try (PDPageContentStream cs = new PDPageContentStream(doc, p2)) {
                writeText(cs, font, 50f, 760f, "Figure 1: Quarterly Bar Chart Caption");
                cs.drawImage(pdImg, 80f, 480f, 360f, 220f);
            }

            doc.save(out);
            return out.toByteArray();
        }
    }

    private void drawLine(PDPageContentStream cs, float x1, float y1, float x2, float y2) throws Exception {
        cs.moveTo(x1, y1);
        cs.lineTo(x2, y2);
        cs.stroke();
    }

    private void writeText(PDPageContentStream cs, PDType1Font font, float x, float y, String text) throws Exception {
        cs.beginText();
        cs.setFont(font, 10f);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }
}
