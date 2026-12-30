package com.cudx.cloud.retrieval.chunker;

import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.tokenizer.TextTokenizer;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 段落或自定义分隔符切块策略（{@link ChunkStrategy#PARAGRAPH}）。
 */
@Component
public class ParagraphChunkingStrategy implements ChunkingStrategy {

    private final TextTokenizer tokenizer;

    /**
     * 构造段落与自定义分隔符切块策略。
     *
     * @param tokenizer 多语言分词与 Token 估算器
     */
    public ParagraphChunkingStrategy(TextTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    @Override
    public String code() {
        return ChunkStrategy.PARAGRAPH.name();
    }

    @Override
    public boolean supports(ChunkStrategy strategy) {
        return strategy == ChunkStrategy.PARAGRAPH;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkOptions options) {
        if (document == null) {
            return List.of();
        }
        String text = document.toPlainText();
        if (text.isBlank()) {
            return List.of();
        }
        int safeSize = TextSplitSupport.safeChunkSize(options.chunkSize());
        int safeOverlap = TextSplitSupport.safeOverlap(options.chunkOverlap(), safeSize);
        String delimiter = (options.customDelimiter() == null || options.customDelimiter().isEmpty())
                ? "\n\n"
                : unescapeDelimiter(options.customDelimiter());

        String[] parts = text.split(Pattern.quote(delimiter));
        List<String> pieces = new ArrayList<>();
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() <= safeSize) {
                pieces.add(trimmed);
            } else {
                pieces.addAll(TextSplitSupport.chunkRecursively(trimmed, safeSize, safeOverlap));
            }
        }
        List<String> merged = TextSplitSupport.mergeWithOverlap(pieces, safeSize, safeOverlap);
        List<ChunkDraft> drafts = new ArrayList<>(merged.size());
        for (int i = 0; i < merged.size(); i++) {
            String content = merged.get(i);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("chunkMode", ChunkType.STANDARD.name());
            drafts.add(new ChunkDraft(
                    ChunkType.STANDARD, i, null, content, content,
                    tokenizer.estimateTokens(content), List.of(), null, meta
            ));
        }
        return drafts;
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.CHUNKER.name(),
                code(),
                "段落 / 自定义分隔符切片",
                "按空行或自定义分隔标记切分并自动合并过短段落",
                true,
                Map.of("strategies", List.of(ChunkStrategy.PARAGRAPH.name()))
        );
    }

    /**
     * 还原自定义分隔符字符串中的常见转义字符。
     *
     * @param raw 原始分隔符配置字符串
     * @return 还原转义字符后的分隔符字符串
     */
    private String unescapeDelimiter(String raw) {
        return raw.replace("\\n", "\n").replace("\\t", "\t");
    }
}
