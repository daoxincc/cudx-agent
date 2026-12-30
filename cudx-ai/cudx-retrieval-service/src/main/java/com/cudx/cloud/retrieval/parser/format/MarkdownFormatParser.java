package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown 文档格式解析器。
 * <p>
 * 识别标题树层级、原子代码块（Code Fence）、表格块与正文段落，完整保留章节路径与表头信息。
 */
@Component
public class MarkdownFormatParser implements FormatDocumentParser {

    private static final Pattern MD_HEADING_PATTERN = Pattern.compile("^(#{1,6})[ \\t]++([^\\r\\n]++)$");

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of("md", "markdown");
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) {
        String normalized = StructuredParserSupport.normalizeLineBreaks(new String(ctx.bytes(), StandardCharsets.UTF_8));
        String[] lines = normalized.split("\n", -1);
        ParseState state = new ParseState();

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                handleCodeFenceLine(state, line);
                continue;
            }
            if (state.inCodeFence) {
                state.buffer.append(line).append('\n');
                continue;
            }
            Matcher headingMatcher = MD_HEADING_PATTERN.matcher(trimmed);
            if (headingMatcher.matches()) {
                state.flush(state.inTable ? BlockType.TABLE : BlockType.PARAGRAPH);
                state.inTable = false;
                int level = headingMatcher.group(1).length();
                String title = headingMatcher.group(2).trim();
                StructuredParserSupport.pushHeading(state.headingStack, level, title);
                state.blocks.add(new DocumentBlock(
                        state.order++, BlockType.HEADING, level,
                        StructuredParserSupport.snapshotPath(state.headingStack),
                        null, trimmed, List.of(), Map.of()
                ));
                continue;
            }
            boolean looksLikeTableLine = trimmed.startsWith("|") && trimmed.endsWith("|") && trimmed.length() > 2;
            if (looksLikeTableLine) {
                if (!state.inTable) {
                    state.flush(BlockType.PARAGRAPH);
                    state.inTable = true;
                }
                state.buffer.append(trimmed).append('\n');
                continue;
            }
            if (state.inTable) {
                state.flush(BlockType.TABLE);
                state.inTable = false;
            }
            if (trimmed.isEmpty()) {
                state.flush(BlockType.PARAGRAPH);
            } else {
                state.buffer.append(line.stripTrailing()).append('\n');
            }
        }
        BlockType tailType = state.inCodeFence ? BlockType.CODE : (state.inTable ? BlockType.TABLE : BlockType.PARAGRAPH);
        state.flush(tailType);
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), 0, Map.of(), state.blocks);
    }

    /**
     * 处理 Markdown 代码围栏开闭状态切换。
     *
     * @param state 逐行解析状态机上下文
     * @param line  当前包含代码围栏标记的原始文本行
     */
    private void handleCodeFenceLine(ParseState state, String line) {
        if (!state.inCodeFence) {
            state.flush(state.inTable ? BlockType.TABLE : BlockType.PARAGRAPH);
            state.inTable = false;
            state.inCodeFence = true;
            state.buffer.append(line).append('\n');
        } else {
            state.buffer.append(line);
            state.blocks.add(new DocumentBlock(
                    state.order++, BlockType.CODE, 0,
                    StructuredParserSupport.snapshotPath(state.headingStack),
                    null, state.buffer.toString().trim(), List.of(), Map.of()
            ));
            state.buffer.setLength(0);
            state.inCodeFence = false;
        }
    }

    /** Markdown 逐行状态机可变上下文。 */
    private static final class ParseState {
        private final List<DocumentBlock> blocks = new ArrayList<>();
        private final Deque<StructuredParserSupport.HeadingEntry> headingStack = new ArrayDeque<>();
        private final StringBuilder buffer = new StringBuilder();
        private boolean inCodeFence;
        private boolean inTable;
        private int order;

        /**
         * 将当前缓冲区内容按指定块类型冲刷为一个结构化文档块。
         *
         * @param type 文档块类型
         */
        private void flush(BlockType type) {
            String content = buffer.toString().trim();
            buffer.setLength(0);
            if (content.isEmpty()) {
                return;
            }
            List<String> headers = type == BlockType.TABLE
                    ? StructuredParserSupport.extractMarkdownTableHeaders(content) : List.of();
            blocks.add(new DocumentBlock(
                    order++, type, 0, StructuredParserSupport.snapshotPath(headingStack),
                    null, content, headers, Map.of()
            ));
        }
    }
}
