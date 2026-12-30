package com.cudx.cloud.retrieval.parser;

import com.cudx.cloud.retrieval.client.VisionModelClient;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.enums.ParseMode;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.parser.format.PdfFormatParser;
import com.cudx.cloud.retrieval.parser.format.StructuredParserSupport;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 多模态视觉增强 PDF 文档解析器 SPI（支撑 {@link ParseMode#AUTO} 与 {@link ParseMode#HIGH_PRECISION}）。
 * <p>
 * 结合本地矢量结构分析与平台视觉大模型（VLM）：
 * <ul>
 *     <li>{@link ParseMode#AUTO}：仅对探测到包含图表、内嵌位图或疑似扫描件的复杂页面按需渲染并调用 VLM，
 *     其余常规文本/表格页直接复用高速本地结构化解析，平衡精度与 Token 成本；</li>
 *     <li>{@link ParseMode#HIGH_PRECISION}：对全部页面（受单文档页数上限保护）启用 VLM 深度版面解析；</li>
 *     <li>全链路安全降级：无可用视觉模型或单页 VLM 异常时自动无缝回退为本地表格+分栏解析，保障入库稳定性。</li>
 * </ul>
 */
@Slf4j
@Component
public class VisionPdfDocumentParser implements DocumentParser {

    private static final Pattern MD_HEADING_PATTERN = Pattern.compile("^(#{1,6})\\s+(.+)$");
    private static final Pattern IMAGE_DESC_PATTERN = Pattern.compile("^\\[(?:图表|图片|Chart|Figure)[：:].*$", Pattern.CASE_INSENSITIVE);

    private final PdfFormatParser pdfFormatParser;
    private final VisionModelClient visionModelClient;
    private final float renderDpi;
    private final int maxVisionPages;

    /**
     * 构造多模态视觉 PDF 解析器。
     *
     * @param pdfFormatParser   本地 PDF 结构化解析器（用于特征扫描、普通页解析与失败降级）
     * @param visionModelClient 多模态视觉大模型客户端
     * @param renderDpi         PDF 页面渲染 DPI
     * @param maxVisionPages    单份文档允许触发视觉解析的最大页数上限
     */
    public VisionPdfDocumentParser(
            PdfFormatParser pdfFormatParser,
            VisionModelClient visionModelClient,
            @Value("${cudx.retrieval.vision.render-dpi:" + RagConstants.PDF_VISION_RENDER_DPI + "}") float renderDpi,
            @Value("${cudx.retrieval.vision.max-pages:" + RagConstants.PDF_VISION_MAX_PAGES_DEFAULT + "}") int maxVisionPages) {
        this.pdfFormatParser = pdfFormatParser;
        this.visionModelClient = visionModelClient;
        this.renderDpi = renderDpi > 0f ? renderDpi : RagConstants.PDF_VISION_RENDER_DPI;
        this.maxVisionPages = maxVisionPages > 0 ? maxVisionPages : RagConstants.PDF_VISION_MAX_PAGES_DEFAULT;
    }

    @Override
    public String code() {
        return RagConstants.PARSER_VISION_PDF;
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public boolean supports(String fileType, ParseMode mode) {
        return "pdf".equalsIgnoreCase(fileType)
                && (mode == ParseMode.AUTO || mode == ParseMode.HIGH_PRECISION);
    }

    @Override
    public ParsedDocument parse(ParseInput input) throws IOException {
        KbIngestionConfig cfg = input.ingestionConfig() != null ? input.ingestionConfig() : KbIngestionConfig.defaults();
        ParseMode mode = cfg.resolvedParseMode();
        byte[] bytes = input.bytes() != null ? input.bytes() : new byte[0];

        List<PdfFormatParser.RawPageSnapshot> snapshots = new ArrayList<>();
        List<DocumentBlock> blocks = new ArrayList<>();
        int totalPages;
        int twoColumnPages = 0;
        int localTablesExtracted = 0;
        int visionPages = 0;
        int visionFallbackPages = 0;
        int visionBudgetUsed = 0;

        try (PDDocument doc = Loader.loadPDF(bytes)) {
            totalPages = doc.getNumberOfPages();
            for (int page = 1; page <= totalPages; page++) {
                PdfFormatParser.RawPageSnapshot snapshot = pdfFormatParser.extractRawPage(doc, page);
                snapshots.add(snapshot);
                if (snapshot.twoColumnDetected()) {
                    twoColumnPages++;
                }
                localTablesExtracted += snapshot.tableCount();
            }

            Set<String> noiseLines = pdfFormatParser.detectNoiseLines(snapshots, cfg.pdfHeaderFooterStripped());
            boolean hasAnyCandidate = snapshots.stream().anyMatch(s -> shouldUseVision(s, mode));
            boolean visionReady = hasAnyCandidate && visionModelClient.isAvailable(cfg.visionModelId(), input.tenantId());
            PDFRenderer renderer = visionReady ? new PDFRenderer(doc) : null;

            int effectiveMaxVisionPages = cfg.resolvedVisionMaxPages(maxVisionPages);
            int order = 0;
            for (PdfFormatParser.RawPageSnapshot snapshot : snapshots) {
                boolean wantVision = shouldUseVision(snapshot, mode) && visionBudgetUsed < effectiveMaxVisionPages;
                if (wantVision && visionReady && renderer != null) {
                    visionBudgetUsed++;
                    Optional<String> visionMarkdown = renderAndInvokeVision(renderer, snapshot.pageNo(), cfg, input.tenantId());
                    if (visionMarkdown.isPresent()) {
                        List<DocumentBlock> vBlocks = convertVisionMarkdownToBlocks(visionMarkdown.get(), snapshot.pageNo(), order);
                        if (!vBlocks.isEmpty()) {
                            blocks.addAll(vBlocks);
                            order += vBlocks.size();
                            visionPages++;
                            continue;
                        }
                    }
                    visionFallbackPages++;
                }
                List<DocumentBlock> localBlocks = pdfFormatParser.materializePageBlocks(
                        snapshot, noiseLines, cfg.pdfHeaderFooterStripped(), order);
                blocks.addAll(localBlocks);
                order += localBlocks.size();
            }
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("parseMode", mode.name());
        metadata.put("twoColumnPages", twoColumnPages);
        metadata.put("tablesExtracted", localTablesExtracted);
        metadata.put("visionPages", visionPages);
        metadata.put("visionFallbackPages", visionFallbackPages);

        log.info("视觉增强 PDF 解析完成: file='{}', mode={}, pages={}, visionPages={}, fallbackPages={}, localTables={}",
                input.fileName(), mode.name(), totalPages, visionPages, visionFallbackPages, localTablesExtracted);
        return new ParsedDocument(input.fileName(), input.fileType(), code(), totalPages, metadata, blocks);
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.PARSER.name(),
                code(),
                "多模态视觉增强 PDF 解析",
                "结合本地结构化表格提取与平台视觉大模型，自动识别图表、复杂合并表与扫描页并还原高保真 Markdown",
                true,
                Map.of("supportedModes", List.of(ParseMode.AUTO.name(), ParseMode.HIGH_PRECISION.name()),
                        "formats", List.of("pdf"))
        );
    }

    /**
     * 判断指定页在当前解析模式下是否应当触发多模态视觉解析。
     *
     * @param snapshot 单页原始提取快照
     * @param mode     当前生效的文档解析模式
     * @return 若应触发视觉解析则返回 {@code true}
     */
    private boolean shouldUseVision(PdfFormatParser.RawPageSnapshot snapshot, ParseMode mode) {
        if (mode == ParseMode.HIGH_PRECISION) {
            return true;
        }
        return snapshot.visualAnalysis() != null
                && snapshot.visualAnalysis().needsVisionEnhancement(snapshot.rawTextLength());
    }

    /**
     * 将指定 PDF 页面渲染为 PNG 字节流并调用视觉大模型解析。
     *
     * @param renderer PDFBox 页面渲染器
     * @param pageNo   当前页码（1-based）
     * @param cfg      知识库入库解析配置
     * @param tenantId 租户标识
     * @return 视觉模型解析出的 Markdown 内容；渲染或调用失败时返回 {@link Optional#empty()}
     */
    private Optional<String> renderAndInvokeVision(PDFRenderer renderer, int pageNo,
                                                   KbIngestionConfig cfg, String tenantId) {
        try {
            float effectiveDpi = cfg.resolvedVisionRenderDpi(renderDpi);
            BufferedImage image = renderer.renderImageWithDPI(pageNo - 1, effectiveDpi, ImageType.RGB);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(image, "png", baos);
            return visionModelClient.parsePdfPageImage(baos.toByteArray(), pageNo, cfg.visionModelId(), tenantId);
        } catch (IOException ex) {
            log.warn("渲染 PDF 第 {} 页为 PNG 图像失败，将降级本地解析: {}", pageNo, ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 将视觉大模型输出的结构化 Markdown 拆分为标准 {@link DocumentBlock} 列表
     * （自动区分标题、Markdown/HTML 表格、图表描述与普通段落）。
     */
    static List<DocumentBlock> convertVisionMarkdownToBlocks(String markdown, int pageNo, int startOrder) {
        String normalized = StructuredParserSupport.normalizeLineBreaks(markdown);
        String[] lines = normalized.split("\n", -1);
        List<DocumentBlock> out = new ArrayList<>();
        Deque<StructuredParserSupport.HeadingEntry> headingStack = new ArrayDeque<>();
        StringBuilder paraBuf = new StringBuilder();
        PageParseState state = new PageParseState(headingStack, pageNo, new int[]{startOrder}, out);
        int idx = 0;

        while (idx < lines.length) {
            String trimmed = lines[idx].trim();

            if (trimmed.isEmpty()) {
                flushParagraphState(paraBuf, state);
                idx++;
                continue;
            }

            // 0. 围栏代码块（``` 或 ~~~），整体作为原子 CODE 块，防止内部 # 注释被误判为 Markdown 标题
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                flushParagraphState(paraBuf, state);
                String fencePrefix = trimmed.startsWith("```") ? "```" : "~~~";
                StringBuilder codeBuf = new StringBuilder();
                codeBuf.append(lines[idx].stripTrailing()).append('\n');
                idx++;
                while (idx < lines.length) {
                    String codeLine = lines[idx];
                    codeBuf.append(codeLine.stripTrailing()).append('\n');
                    idx++;
                    if (codeLine.trim().startsWith(fencePrefix)) {
                        break;
                    }
                }
                String codeText = codeBuf.toString().trim();
                if (!codeText.isEmpty()) {
                    out.add(new DocumentBlock(
                            state.orderRef()[0]++, BlockType.CODE, 0, StructuredParserSupport.snapshotPath(headingStack),
                            pageNo, codeText, List.of(), Map.of("source", "vision_pdf")
                    ));
                }
                continue;
            }

            // 1. HTML <table> 合并单元格表格块
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("<table")) {
                flushParagraphState(paraBuf, state);
                StringBuilder htmlTable = new StringBuilder();
                while (idx < lines.length) {
                    htmlTable.append(lines[idx]).append('\n');
                    if (lines[idx].toLowerCase(Locale.ROOT).contains("</table>")) {
                        idx++;
                        break;
                    }
                    idx++;
                }
                String tableContent = htmlTable.toString().trim();
                if (!tableContent.isEmpty()) {
                    out.add(new DocumentBlock(
                            state.orderRef()[0]++, BlockType.TABLE, 0, StructuredParserSupport.snapshotPath(headingStack),
                            pageNo, tableContent, List.of(), Map.of("source", "vision_pdf", "hasMergedCells", true)
                    ));
                }
                continue;
            }

            // 2. 标准 Markdown 表格块
            if (trimmed.startsWith("|") && trimmed.endsWith("|")) {
                flushParagraphState(paraBuf, state);
                StringBuilder mdTable = new StringBuilder();
                while (idx < lines.length && lines[idx].trim().startsWith("|")) {
                    mdTable.append(lines[idx].trim()).append('\n');
                    idx++;
                }
                String tableText = mdTable.toString().trim();
                List<String> headers = StructuredParserSupport.extractMarkdownTableHeaders(tableText);
                out.add(new DocumentBlock(
                        state.orderRef()[0]++, BlockType.TABLE, 0, StructuredParserSupport.snapshotPath(headingStack),
                        pageNo, tableText, headers, Map.of("source", "vision_pdf")
                ));
                continue;
            }

            // 3. Markdown 标题
            Matcher hm = MD_HEADING_PATTERN.matcher(trimmed);
            if (hm.matches()) {
                flushParagraphState(paraBuf, state);
                int level = hm.group(1).length();
                String title = hm.group(2).trim();
                StructuredParserSupport.pushHeading(headingStack, level, title);
                out.add(new DocumentBlock(
                        state.orderRef()[0]++, BlockType.HEADING, level, StructuredParserSupport.snapshotPath(headingStack),
                        pageNo, title, List.of(), Map.of("source", "vision_pdf")
                ));
                idx++;
                continue;
            }

            // 4. 图表/图片语义描述块
            if (IMAGE_DESC_PATTERN.matcher(trimmed).matches()) {
                flushParagraphState(paraBuf, state);
                out.add(new DocumentBlock(
                        state.orderRef()[0]++, BlockType.IMAGE_DESC, 0, StructuredParserSupport.snapshotPath(headingStack),
                        pageNo, trimmed, List.of(), Map.of("source", "vision_pdf")
                ));
                idx++;
                continue;
            }

            if (!paraBuf.isEmpty()) {
                paraBuf.append('\n');
            }
            paraBuf.append(trimmed);
            idx++;
        }

        flushParagraphState(paraBuf, state);
        return out;
    }

    /** 局部段落缓冲状态封装（保持方法参数精简）。 */
    private record PageParseState(
            Deque<StructuredParserSupport.HeadingEntry> headingStack,
            int pageNo,
            int[] orderRef,
            List<DocumentBlock> out
    ) {}

    /**
     * 将当前页面段落缓冲区冲刷为段落文档块并追加至解析状态。
     *
     * @param paraBuf 段落文本缓冲区
     * @param state   页面解析状态上下文
     */
    private static void flushParagraphState(StringBuilder paraBuf, PageParseState state) {
        String text = paraBuf.toString().trim();
        paraBuf.setLength(0);
        if (text.isEmpty()) {
            return;
        }
        state.out().add(new DocumentBlock(
                state.orderRef()[0]++, BlockType.PARAGRAPH, 0,
                StructuredParserSupport.snapshotPath(state.headingStack()),
                state.pageNo(), text, List.of(), Map.of("source", "vision_pdf")
        ));
    }
}
