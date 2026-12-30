package com.cudx.cloud.retrieval.parser;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.ParseMode;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.parser.format.DocxFormatParser;
import com.cudx.cloud.retrieval.parser.format.FormatDocumentParser;
import com.cudx.cloud.retrieval.parser.format.HtmlFormatParser;
import com.cudx.cloud.retrieval.parser.format.MarkdownFormatParser;
import com.cudx.cloud.retrieval.parser.format.PdfFormatParser;
import com.cudx.cloud.retrieval.parser.format.PlainTextFormatParser;
import com.cudx.cloud.retrieval.parser.format.PptxFormatParser;
import com.cudx.cloud.retrieval.parser.format.XlsxFormatParser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 本地结构化文档解析门面路由器（默认解析引擎，零外部依赖）。
 * <p>
 * 负责将不同扩展名的文档统一分发至对应的 {@link FormatDocumentParser} 格式策略实现：
 * <ul>
 *     <li>PDF：自适应单/双栏版面重排、全页及奇偶交替页眉/页脚清洗与页码定位；</li>
 *     <li>Word (.docx)：按 BodyElement 真实顺序交错解析段落、标题层级与表格；</li>
 *     <li>Excel (.xlsx)：自动识别表头并按行组分片复写表头；</li>
 *     <li>PPT (.pptx) / HTML / Markdown / 纯文本：各自独立解析并统一输出 {@link ParsedDocument}。</li>
 * </ul>
 */
@Component
public class LocalStructuredDocumentParser implements DocumentParser {

    private final Map<String, FormatDocumentParser> parserRegistry;
    private final FormatDocumentParser fallbackParser;

    /**
     * Spring 依赖注入构造器：自动汇聚容器中所有 {@link FormatDocumentParser} 实现。
     *
     * @param formatParsers 已注册的各文档格式解析策略列表
     */
    @Autowired
    public LocalStructuredDocumentParser(List<FormatDocumentParser> formatParsers) {
        Map<String, FormatDocumentParser> registry = new HashMap<>();
        FormatDocumentParser fallback = null;
        if (formatParsers != null) {
            for (FormatDocumentParser parser : formatParsers) {
                if (parser.supportedFileTypes() == null || parser.supportedFileTypes().isEmpty()) {
                    fallback = parser;
                    continue;
                }
                for (String type : parser.supportedFileTypes()) {
                    registry.put(type.toLowerCase(Locale.ROOT), parser);
                }
            }
        }
        this.parserRegistry = Map.copyOf(registry);
        this.fallbackParser = fallback != null ? fallback : new PlainTextFormatParser();
    }

    /**
     * 默认无参构造器（面向无容器单元测试与独立工具调用，自动装配全部内置格式解析器）。
     */
    public LocalStructuredDocumentParser() {
        this(List.of(
                new PdfFormatParser(),
                new DocxFormatParser(),
                new XlsxFormatParser(),
                new PptxFormatParser(),
                new HtmlFormatParser(),
                new MarkdownFormatParser(),
                new PlainTextFormatParser()
        ));
    }

    @Override
    public String code() {
        return RagConstants.PARSER_LOCAL_STRUCTURED;
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public boolean supports(String fileType, ParseMode mode) {
        return true;
    }

    @Override
    public ParsedDocument parse(ParseInput input) throws IOException {
        String fileName = input.fileName() != null ? input.fileName() : "untitled.txt";
        String fileType = input.fileType() != null ? input.fileType().toLowerCase(Locale.ROOT) : "txt";
        KbIngestionConfig cfg = input.ingestionConfig() != null ? input.ingestionConfig() : KbIngestionConfig.defaults();
        byte[] bytes = input.bytes() != null ? input.bytes() : new byte[0];

        FormatDocumentParser delegate = parserRegistry.getOrDefault(fileType, fallbackParser);
        return delegate.parse(new FormatDocumentParser.FormatParseContext(fileName, fileType, code(), bytes, cfg));
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.PARSER.name(),
                code(),
                "标准结构化文档解析",
                "内置多格式结构化解析引擎，支持双栏 PDF 自适应分栏、章节层级、表格表头复写、代码块与奇偶页眉清洗",
                true,
                Map.of("supportedModes", List.of(ParseMode.STANDARD.name(), ParseMode.AUTO.name()),
                        "formats", List.of("pdf", "docx", "xlsx", "pptx", "md", "html", "txt"))
        );
    }
}
