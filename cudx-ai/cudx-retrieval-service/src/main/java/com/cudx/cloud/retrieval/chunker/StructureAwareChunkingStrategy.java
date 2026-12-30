package com.cudx.cloud.retrieval.chunker;

import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.tokenizer.TextTokenizer;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 结构感知切片策略（统一承载 {@link ChunkStrategy#RECURSIVE} 与 {@link ChunkStrategy#MARKDOWN}）。
 * <p>
 * 直接基于 {@link ParsedDocument} 语义块工作：
 * <ul>
 *     <li>自动沿章节标题边界切分并保留完整 {@code headingPath} 与来源页码 {@code pageNo}；</li>
 *     <li>对 {@link BlockType#CODE} 代码块做原子保护，不破坏代码围栏结构；</li>
 *     <li>对 {@link BlockType#TABLE} 超长表格按行切分并自动复写表头。</li>
 * </ul>
 */
@Component
public class StructureAwareChunkingStrategy implements ChunkingStrategy {

    private final TextTokenizer tokenizer;

    /**
     * 构造结构感知切片策略。
     *
     * @param tokenizer 多语言分词与 Token 估算器
     */
    public StructureAwareChunkingStrategy(TextTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    @Override
    public String code() {
        return ChunkStrategy.RECURSIVE.name();
    }

    @Override
    public boolean supports(ChunkStrategy strategy) {
        return strategy == ChunkStrategy.RECURSIVE || strategy == ChunkStrategy.MARKDOWN;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkOptions options) {
        if (document == null || document.blocks() == null || document.blocks().isEmpty()) {
            return List.of();
        }
        int safeSize = TextSplitSupport.safeChunkSize(options.chunkSize());
        int safeOverlap = TextSplitSupport.safeOverlap(options.chunkOverlap(), safeSize);
        KbIngestionConfig ingCfg = options.ingestionConfig() != null ? options.ingestionConfig() : KbIngestionConfig.defaults();
        boolean preserveHeader = ingCfg.tableHeaderPreserved();
        boolean markdownMode = options.strategy() == ChunkStrategy.MARKDOWN;

        List<ChunkDraft> drafts = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        List<String> currentPath = List.of();
        Integer currentPageNo = null;

        for (DocumentBlock block : document.blocks()) {
            String blockText = block.content() != null ? block.content().trim() : "";
            if (blockText.isEmpty()) {
                continue;
            }
            List<String> blockPath = block.headingPath() != null ? block.headingPath() : List.of();

            // 章节边界变化（标题块或标题路径变化）时，先将上一章节缓冲区落片，避免跨章混拼
            boolean sectionChanged = block.type() == BlockType.HEADING
                    || (!currentPath.isEmpty() && !currentPath.equals(blockPath));
            if (sectionChanged && !buffer.isEmpty()) {
                flushBuffer(drafts, buffer.toString(), currentPath, currentPageNo, safeSize, safeOverlap, markdownMode);
                buffer.setLength(0);
                currentPageNo = null;
            }

            if (block.type() == BlockType.HEADING) {
                currentPath = blockPath;
                if (block.pageNo() != null) {
                    currentPageNo = block.pageNo();
                }
                continue;
            }

            if (block.type() == BlockType.TABLE) {
                if (!buffer.isEmpty()) {
                    flushBuffer(drafts, buffer.toString(), currentPath, currentPageNo, safeSize, safeOverlap, markdownMode);
                    buffer.setLength(0);
                }
                List<String> tableChunks = TextSplitSupport.splitMarkdownTablePreservingHeader(blockText, safeSize, preserveHeader);
                for (String tc : tableChunks) {
                    String display = decorateMarkdownPrefix(tc, blockPath, markdownMode);
                    drafts.add(buildDraft(drafts.size(), display, blockPath, block.pageNo(), BlockType.TABLE));
                }
                currentPath = blockPath;
                currentPageNo = block.pageNo();
                continue;
            }

            if (block.type() == BlockType.CODE) {
                if (!buffer.isEmpty() && buffer.length() + 2 + blockText.length() > safeSize) {
                    flushBuffer(drafts, buffer.toString(), currentPath, currentPageNo, safeSize, safeOverlap, markdownMode);
                    buffer.setLength(0);
                    currentPageNo = null;
                }
                if (blockText.length() > safeSize) {
                    // 超长代码块单独成片，尽量避免截断代码语义
                    String display = decorateMarkdownPrefix(blockText, blockPath, markdownMode);
                    drafts.add(buildDraft(drafts.size(), display, blockPath, block.pageNo(), BlockType.CODE));
                    currentPath = blockPath;
                    currentPageNo = block.pageNo();
                } else {
                    appendToBuffer(buffer, blockText);
                    currentPath = blockPath;
                    if (currentPageNo == null) {
                        currentPageNo = block.pageNo();
                    }
                }
                continue;
            }

            // 普通段落与列表项：按窗口累积，超限后递归语义落片
            if (currentPageNo == null && block.pageNo() != null) {
                currentPageNo = block.pageNo();
            }
            if (currentPath.isEmpty() && !blockPath.isEmpty()) {
                currentPath = blockPath;
            }
            if (!buffer.isEmpty() && buffer.length() + 2 + blockText.length() > safeSize) {
                flushBuffer(drafts, buffer.toString(), currentPath, currentPageNo, safeSize, safeOverlap, markdownMode);
                buffer.setLength(0);
                currentPageNo = block.pageNo();
                currentPath = blockPath;
            }
            appendToBuffer(buffer, blockText);
            if (buffer.length() >= safeSize) {
                flushBuffer(drafts, buffer.toString(), currentPath, currentPageNo, safeSize, safeOverlap, markdownMode);
                buffer.setLength(0);
                currentPageNo = null;
            }
        }

        if (!buffer.isEmpty()) {
            flushBuffer(drafts, buffer.toString(), currentPath, currentPageNo, safeSize, safeOverlap, markdownMode);
        }
        return drafts;
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.CHUNKER.name(),
                code(),
                "结构感知语义切片",
                "按章节标题、表格边界与代码块原子边界切分，自动保留表格表头与页码元数据",
                true,
                Map.of("strategies", List.of(ChunkStrategy.RECURSIVE.name(), ChunkStrategy.MARKDOWN.name()))
        );
    }

    /**
     * 将累积正文按语义递归落片并记录章节与页码元数据。
     *
     * @param drafts       切片草稿输出列表
     * @param raw          缓冲区累积的原始正文
     * @param headingPath  当前章节标题路径
     * @param pageNo       当前页码（可为空）
     * @param safeSize     安全切片大小上限
     * @param safeOverlap  安全切片重叠长度
     * @param markdownMode 是否处于 Markdown 切片模式
     */
    private void flushBuffer(List<ChunkDraft> drafts, String raw, List<String> headingPath, Integer pageNo,
                             int safeSize, int safeOverlap, boolean markdownMode) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        List<String> pieces = trimmed.length() <= safeSize
                ? List.of(trimmed)
                : TextSplitSupport.chunkRecursively(trimmed, safeSize, safeOverlap);
        for (String piece : pieces) {
            String display = decorateMarkdownPrefix(piece, headingPath, markdownMode);
            drafts.add(buildDraft(drafts.size(), display, headingPath, pageNo, BlockType.PARAGRAPH));
        }
    }

    /**
     * Markdown 模式下保留历史兼容的标题面包屑前缀展示风格。
     *
     * @param body         切片正文内容
     * @param headingPath  当前章节标题路径
     * @param markdownMode 是否处于 Markdown 切片模式
     * @return 装饰后的切片展示文本
     */
    private String decorateMarkdownPrefix(String body, List<String> headingPath, boolean markdownMode) {
        if (!markdownMode || headingPath == null || headingPath.isEmpty()) {
            return body;
        }
        String breadcrumb = String.join(" > ", headingPath);
        return "【" + breadcrumb + "】\n" + body;
    }

    /**
     * 构造标准切片草稿并填充结构化元数据。
     *
     * @param index       切片顺序索引
     * @param content     切片文本内容
     * @param headingPath 章节标题路径
     * @param pageNo      来源页码（可为空）
     * @param blockType   语义块类型
     * @return 构造完成的标准切片草稿
     */
    private ChunkDraft buildDraft(int index, String content, List<String> headingPath, Integer pageNo, BlockType blockType) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("chunkMode", ChunkType.STANDARD.name());
        meta.put("blockType", blockType.name());
        if (headingPath != null && !headingPath.isEmpty()) {
            meta.put("headingPath", String.join(" > ", headingPath));
        }
        if (pageNo != null) {
            meta.put("pageNo", pageNo);
        }
        int tokens = tokenizer.estimateTokens(content);
        return new ChunkDraft(
                ChunkType.STANDARD, index, null, content, content,
                tokens, headingPath != null ? headingPath : List.of(), pageNo, meta
        );
    }

    /**
     * 向段落缓冲区追加文本。
     *
     * @param buffer 段落文本缓冲区
     * @param text   待追加的文本片段
     */
    private void appendToBuffer(StringBuilder buffer, String text) {
        if (!buffer.isEmpty()) {
            buffer.append("\n\n");
        }
        buffer.append(text);
    }
}
