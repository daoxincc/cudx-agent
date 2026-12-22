package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯文本、代码与配置类文件兜底格式解析器（按空行拆分为段落块）。
 */
@Component
public class PlainTextFormatParser implements FormatDocumentParser {

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of();
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) {
        String raw = new String(ctx.bytes(), StandardCharsets.UTF_8);
        String normalized = StructuredParserSupport.normalizeLineBreaks(raw).trim();
        List<DocumentBlock> blocks = new ArrayList<>();
        if (!normalized.isEmpty()) {
            int order = 0;
            for (String para : normalized.split("\n{2,}")) {
                String trimmed = para.trim();
                if (!trimmed.isEmpty()) {
                    blocks.add(DocumentBlock.ofText(order++, BlockType.PARAGRAPH, List.of(), trimmed));
                }
            }
        }
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), 0, Map.of(), blocks);
    }
}
