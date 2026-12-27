package com.cudx.cloud.retrieval.parser;

import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.retrieval.client.VisionModelClient;
import com.cudx.cloud.retrieval.constant.RagConstants;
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
import java.util.Map;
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
    void shouldExtractHtmlPrintedFilledHeaderAndMultiLineCellPdfTableAsSingleTable() throws Exception {
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                writeText(cs, font, 40f, 770f, "1.1 Security Benchmark Comparison");

                // 模拟 Chrome / WeasyPrint 导出：深蓝填充表头带 + 批量细长填充矩形网格线（同一 path 一次 fill）
                float[] xs = {40f, 160f, 300f, 430f, 550f};
                float[] ys = {750f, 720f, 670f, 640f};

                // 深蓝表头背景矩形（无描边）
                cs.setNonStrokingColor(new Color(15, 23, 42));
                cs.addRect(xs[0], ys[1], xs[4] - xs[0], ys[0] - ys[1]);
                cs.fill();

                // 批量绘制所有细长灰色横线与竖线（模拟一次 fill 批量画 >2 条细边框线）
                cs.setNonStrokingColor(new Color(203, 213, 225));
                for (float y : ys) {
                    cs.addRect(xs[0], y - 0.5f, xs[4] - xs[0], 1.0f);
                }
                for (float x : xs) {
                    cs.addRect(x - 0.5f, ys[3], 1.0f, ys[0] - ys[3]);
                }
                cs.fill();

                cs.setNonStrokingColor(Color.WHITE);
                writeText(cs, font, 48f, 732f, "Dimension");
                writeText(cs, font, 168f, 732f, "GPT-6.2 Cyber");
                writeText(cs, font, 308f, 732f, "GPT-6.3 Astra");
                writeText(cs, font, 438f, 732f, "Claude Opus 5.6");

                cs.setNonStrokingColor(Color.BLACK);
                // 第 1 数据行含 3 行换行单元格
                writeText(cs, font, 48f, 704f, "API Price (In/Out)");
                writeText(cs, font, 168f, 704f, "$40 / $200");
                writeText(cs, font, 168f, 691f, "(<=272K)");
                writeText(cs, font, 168f, 678f, "$80 / $300 (>272K)");
                writeText(cs, font, 308f, 704f, "$8 / $40");
                writeText(cs, font, 438f, 704f, "$4 / $20");

                // 第 2 数据行
                writeText(cs, font, 48f, 652f, "ExploitBench Plus");
                writeText(cs, font, 168f, 652f, "82.7% (43/52)");
                writeText(cs, font, 308f, 652f, "71.2% (37/52)");
                writeText(cs, font, 438f, 652f, "-");
            }
            doc.save(out);
            pdfBytes = out.toByteArray();
        }

        ParsedDocument parsed = localParser.parse(new DocumentParser.ParseInput(
                "html_printed_report.pdf", "pdf", pdfBytes, KbIngestionConfig.defaults()
        ));

        List<DocumentBlock> tables = parsed.blocks().stream()
                .filter(b -> b.type() == BlockType.TABLE)
                .toList();
        assertThat(tables).hasSize(1);
        assertThat(tables.getFirst().tableHeaders())
                .containsExactly("Dimension", "GPT-6.2 Cyber", "GPT-6.3 Astra", "Claude Opus 5.6");
        assertThat(tables.getFirst().content())
                .contains("| API Price (In/Out) | $40 / $200 (<=272K) $80 / $300 (>272K) | $8 / $40 | $4 / $20 |")
                .contains("| ExploitBench Plus | 82.7% (43/52) | 71.2% (37/52) | - |");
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

    @Test
    void shouldPreserveFencedCodeBlockAndAvoidPollutingHeadingPathInVisionMarkdown() {
        String visionMd = """
                ## 2.2 分层路由与 272K 悬崖防护示例

                ```python
                # 分层安全审查伪代码：防止越过 272K 计费悬崖
                def route_security_review(diff_text: str) -> dict:
                    # 仅在高危工单路由至 gpt-6.2-cyber
                    return {"model": "gpt-6.2-cyber"}
                ```

                ## 2.3 关键风险提示与行动清单

                - [维持不变] 常规开发继续使用主力模型栈。
                """;

        List<DocumentBlock> blocks = VisionPdfDocumentParser.convertVisionMarkdownToBlocks(visionMd, 3, 0);

        List<DocumentBlock> codeBlocks = blocks.stream()
                .filter(b -> b.type() == BlockType.CODE)
                .toList();
        assertThat(codeBlocks).hasSize(1);
        assertThat(codeBlocks.getFirst().content())
                .contains("# 分层安全审查伪代码")
                .contains("def route_security_review")
                .contains("# 仅在高危工单路由至 gpt-6.2-cyber");
        assertThat(codeBlocks.getFirst().headingPath())
                .containsExactly("2.2 分层路由与 272K 悬崖防护示例");

        DocumentBlock riskPara = blocks.stream()
                .filter(b -> b.type() == BlockType.PARAGRAPH && b.content().contains("维持不变"))
                .findFirst()
                .orElseThrow();
        assertThat(riskPara.headingPath())
                .containsExactly("2.3 关键风险提示与行动清单");
    }

    @Test
    void shouldDetectTruncationReasonAndSafelyStripOnlyOuterMarkdownFence() {
        assertThat(VisionModelClient.isTruncatedFinishReason("length")).isTrue();
        assertThat(VisionModelClient.isTruncatedFinishReason("MAX_TOKENS")).isTrue();
        assertThat(VisionModelClient.isTruncatedFinishReason("stop")).isFalse();
        assertThat(VisionModelClient.isTruncatedFinishReason(null)).isFalse();

        assertThat(VisionModelClient.stripOuterMarkdownFence("```markdown\n# Title\nBody\n```"))
                .isEqualTo("# Title\nBody");
        String pythonCode = "```python\n# comment\nprint(1)\n```";
        assertThat(VisionModelClient.stripOuterMarkdownFence(pythonCode))
                .isEqualTo(pythonCode);

        ModelRuntimeConfig withCustomMax = new ModelRuntimeConfig(
                null, null, "p", ModelProviderType.OPENAI_COMPATIBLE,
                "https://example.com", "k", "gemini-pro", "Gemini Pro",
                ModelType.CHAT, true, true, 128000, Map.of(), 32768
        );
        ModelRuntimeConfig withoutCustomMax = new ModelRuntimeConfig(
                null, null, "p", ModelProviderType.OPENAI_COMPATIBLE,
                "https://example.com", "k", "gpt-4o", "GPT-4o",
                ModelType.CHAT, true, false, 128000, Map.of()
        );
        assertThat(VisionModelClient.resolveMaxTokens(withCustomMax)).isEqualTo(32768);
        assertThat(VisionModelClient.resolveMaxTokens(withoutCustomMax)).isEqualTo(RagConstants.PDF_VISION_MAX_TOKENS);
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
