package com.cudx.cloud.retrieval.service.impl;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.retrieval.chunker.ChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.FixedWindowChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.ParagraphChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.ParentChildChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.StructureAwareChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.TextSplitSupport;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.parser.LocalStructuredDocumentParser;
import com.cudx.cloud.retrieval.parser.format.FormatDocumentParser;
import com.cudx.cloud.retrieval.parser.format.MarkdownFormatParser;
import com.cudx.cloud.retrieval.parser.format.PlainTextFormatParser;
import com.cudx.cloud.retrieval.parser.format.PptxFormatParser;
import com.cudx.cloud.retrieval.service.DocumentParsingService;
import com.cudx.cloud.retrieval.tokenizer.IcuMultilingualTokenizer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.geom.Rectangle2D;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 切片策略（{@link TextSplitSupport} / {@link ParagraphChunkingStrategy} / {@link FixedWindowChunkingStrategy}）、
 * {@link PptxFormatParser}、{@link DocumentParsingServiceImpl} 与 {@link WebSearchServiceImpl} 单元测试。
 */
class ChunkingParserAndServiceTest {

    private static HttpServer mockWebServer;
    private static String mockBaseUrl;

    private final IcuMultilingualTokenizer tokenizer = new IcuMultilingualTokenizer();

    @BeforeAll
    static void startMockWebServer() throws IOException {
        mockWebServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockWebServer.createContext("/search", ex -> writeJson(ex, 200,
                "{\"results\":["
                        + "{\"title\":\"Spring AI\",\"url\":\"https://spring.io/ai\",\"content\":\"Spring AI intro\",\"score\":9.5},"
                        + "{\"title\":\"NoUrl\",\"url\":\"\",\"content\":\"skip\",\"score\":1.0},"
                        + "{\"title\":\"Java 21\",\"url\":\"https://openjdk.org\",\"content\":\"Virtual threads\",\"score\":8.0}"
                        + "]}"));
        mockWebServer.createContext("/search-err/search", ex -> writeJson(ex, 500, "{\"error\":\"down\"}"));
        mockWebServer.start();
        mockBaseUrl = "http://127.0.0.1:" + mockWebServer.getAddress().getPort();
    }

    @AfterAll
    static void stopMockWebServer() {
        if (mockWebServer != null) {
            mockWebServer.stop(0);
        }
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    @Test
    void shouldSplitTextRecursivelyFixedWindowAndPreserveMarkdownTableHeaders() {
        assertTrue(TextSplitSupport.chunkRecursively("   ", 100, 10).isEmpty());
        assertTrue(TextSplitSupport.chunkByFixedWindow(null, 100, 10).isEmpty());
        assertTrue(TextSplitSupport.splitMarkdownTablePreservingHeader("", 100, true).isEmpty());

        // 长文本递归切分（含中英文标点与超长无标点段落回退固定窗）
        String longChinese = "第一句用于测试递归切分效果。第二句继续补充业务上下文！第三句检验问号切分？"
                + "第四句带有分号；第五句带有逗号，最后一段是没有标点的超长字符串" + "A".repeat(260);
        List<String> recursiveChunks = TextSplitSupport.chunkRecursively(longChinese, 120, 20);
        assertTrue(recursiveChunks.size() >= 3);

        // 固定窗口滑窗
        List<String> fixed = TextSplitSupport.chunkByFixedWindow("0123456789".repeat(30), 100, 20);
        assertTrue(fixed.size() >= 3);

        // Markdown 表格超长切分保留表头
        StringBuilder table = new StringBuilder("| 指标 | 数值 |\n| --- | --- |\n");
        for (int i = 0; i < 15; i++) {
            table.append("| 指标项").append(i).append(" | 详细说明文本内容 ").append(i).append(" |\n");
        }
        List<String> preserved = TextSplitSupport.splitMarkdownTablePreservingHeader(table.toString(), 140, true);
        assertTrue(preserved.size() >= 2);
        for (String part : preserved) {
            assertTrue(part.startsWith("| 指标 | 数值 |\n| --- | --- |"));
        }

        // preserveHeader=false 回退递归切分；短表格直接原样返回
        List<String> shortTable = TextSplitSupport.splitMarkdownTablePreservingHeader("| a | b |\n| - | - |\n| 1 | 2 |", 200, true);
        assertEquals(1, shortTable.size());
        List<String> noPreserve = TextSplitSupport.splitMarkdownTablePreservingHeader(table.toString(), 140, false);
        assertFalse(noPreserve.isEmpty());
    }

    @Test
    void shouldChunkByParagraphAndFixedWindowStrategies() {
        ParagraphChunkingStrategy paragraph = new ParagraphChunkingStrategy(tokenizer);
        FixedWindowChunkingStrategy fixed = new FixedWindowChunkingStrategy(tokenizer);

        assertTrue(paragraph.supports(ChunkStrategy.PARAGRAPH));
        assertFalse(paragraph.supports(ChunkStrategy.FIXED));
        assertNotNull(paragraph.describe());
        assertTrue(fixed.supports(ChunkStrategy.FIXED));
        assertNotNull(fixed.describe());

        ParsedDocument emptyDoc = new ParsedDocument("a.txt", "txt", "LOCAL", 1, Map.of(), List.of());
        ChunkingStrategy.ChunkOptions opts = new ChunkingStrategy.ChunkOptions(
                ChunkStrategy.PARAGRAPH, 120, 20, "\\n---\\n", KbIngestionConfig.defaults()
        );
        assertTrue(paragraph.chunk(null, opts).isEmpty());
        assertTrue(paragraph.chunk(emptyDoc, opts).isEmpty());
        assertTrue(fixed.chunk(null, opts).isEmpty());
        assertTrue(fixed.chunk(emptyDoc, opts).isEmpty());

        String text = "段落一内容\n---\n" + "超长段落内容。".repeat(30) + "\n---\n段落三内容";
        ParsedDocument doc = new ParsedDocument("a.txt", "txt", "LOCAL", 1, Map.of(), List.of(
                new DocumentBlock(0, BlockType.PARAGRAPH, 0, List.of(), 1, text, List.of(), Map.of())
        ));
        List<ChunkDraft> paraDrafts = paragraph.chunk(doc, opts);
        assertTrue(paraDrafts.size() >= 2);

        List<ChunkDraft> fixedDrafts = fixed.chunk(doc, new ChunkingStrategy.ChunkOptions(
                ChunkStrategy.FIXED, 120, 20, "", KbIngestionConfig.defaults()
        ));
        assertTrue(fixedDrafts.size() >= 2);
    }

    @Test
    void shouldParsePptxSlidesWithTextBoxesAndTables() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFSlide slide = ppt.createSlide();
            XSLFTextBox box = slide.createTextBox();
            box.setAnchor(new Rectangle2D.Double(20, 20, 300, 60));
            box.setText("CUDX Agent 架构演进");

            XSLFTable table = slide.createTable(2, 2);
            XSLFTableRow header = table.getRows().get(0);
            header.getCells().get(0).setText("模块");
            header.getCells().get(1).setText("职责");
            XSLFTableRow row = table.getRows().get(1);
            row.getCells().get(0).setText("Retrieval");
            row.getCells().get(1).setText("混合检索");
            ppt.write(out);
        }

        PptxFormatParser parser = new PptxFormatParser();
        assertTrue(parser.supportedFileTypes().contains("pptx"));
        ParsedDocument doc = parser.parse(new FormatDocumentParser.FormatParseContext(
                "deck.pptx", "pptx", "LOCAL_STRUCTURED", out.toByteArray(), KbIngestionConfig.defaults()
        ));
        assertEquals(1, doc.totalPages());
        assertTrue(doc.blocks().stream().anyMatch(b -> b.type() == BlockType.HEADING && b.content().contains("Slide 1")));
        assertTrue(doc.blocks().stream().anyMatch(b -> b.type() == BlockType.PARAGRAPH && b.content().contains("架构演进")));
        assertTrue(doc.blocks().stream().anyMatch(b -> b.type() == BlockType.TABLE && b.content().contains("Retrieval")));
    }

    @Test
    void shouldExtractTextAndChunkViaDocumentParsingServiceFacade() throws IOException {
        LocalStructuredDocumentParser localParser = new LocalStructuredDocumentParser(
                List.of(new MarkdownFormatParser(), new PlainTextFormatParser())
        );
        StructureAwareChunkingStrategy structureAware = new StructureAwareChunkingStrategy(tokenizer);
        DocumentParsingServiceImpl facade = new DocumentParsingServiceImpl(
                localParser,
                List.of(
                        structureAware,
                        new ParagraphChunkingStrategy(tokenizer),
                        new FixedWindowChunkingStrategy(tokenizer),
                        new ParentChildChunkingStrategy(structureAware, tokenizer)
                )
        );

        String extracted = facade.extractText("notes.txt", "第一行\n第二行".getBytes(StandardCharsets.UTF_8));
        assertTrue(extracted.contains("第一行"));
        assertTrue(facade.extractText("noext", "hello".getBytes(StandardCharsets.UTF_8)).contains("hello"));

        assertTrue(facade.chunkText((DocumentParsingService.ChunkRequest) null).isEmpty());
        assertTrue(facade.chunkText("   ", 100, 10).isEmpty());
        assertTrue(facade.chunkParentChild(" ", 100, 10).isEmpty());

        List<String> mdChunks = facade.chunkText(new DocumentParsingService.ChunkRequest(
                "# 标题一\n这里是正文内容。\n\n## 标题二\n另一段正文内容。",
                ChunkStrategy.MARKDOWN.name(), 200, 20, null
        ));
        assertFalse(mdChunks.isEmpty());

        List<String> defaultChunks = facade.chunkText("第一段内容。".repeat(25), 120, 20);
        assertTrue(defaultChunks.size() >= 1);

        List<DocumentParsingService.ParentChildChunk> pcChunks =
                facade.chunkParentChild("第一句用于父子切片测试。".repeat(40), 120, 20);
        assertFalse(pcChunks.isEmpty());
        assertNotNull(pcChunks.getFirst().parentContent());
        assertNotNull(pcChunks.getFirst().childContent());
    }

    @Test
    void shouldSearchWebViaSearxngAndBlockInternalUrlsInFetchWebPage() {
        WebSearchServiceImpl webService = new WebSearchServiceImpl(mockBaseUrl + "/", mockBaseUrl + "/");

        assertTrue(webService.searchWeb("  ", 5).isEmpty());

        List<CitationItem> results = webService.searchWeb("Spring AI", 2);
        assertEquals(2, results.size());
        assertEquals("Spring AI", results.getFirst().title());
        assertEquals("https://spring.io/ai", results.getFirst().urlOrFileName());
        assertEquals(9.5, results.getFirst().score(), 1e-6);

        // 搜索失败抛 IllegalStateException
        WebSearchServiceImpl errService = new WebSearchServiceImpl(mockBaseUrl + "/search-err", mockBaseUrl);
        assertThrows(IllegalStateException.class, () -> errService.searchWeb("fail", 3));

        // 抓取内网地址必须被 SSRF 拦截
        assertThrows(BusinessException.class, () -> webService.fetchWebPage("http://127.0.0.1:8080/secret", 2000));
        assertThrows(BusinessException.class, () -> webService.fetchWebPage("http://169.254.169.254/latest/meta-data/", 2000));
    }
}
