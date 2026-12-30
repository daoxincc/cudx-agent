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

/**
 * 固定窗口滑窗切块策略（{@link ChunkStrategy#FIXED}）。
 */
@Component
public class FixedWindowChunkingStrategy implements ChunkingStrategy {

    private final TextTokenizer tokenizer;

    /**
     * 构造固定滑窗切块策略。
     *
     * @param tokenizer 多语言分词与 Token 估算器
     */
    public FixedWindowChunkingStrategy(TextTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    @Override
    public String code() {
        return ChunkStrategy.FIXED.name();
    }

    @Override
    public boolean supports(ChunkStrategy strategy) {
        return strategy == ChunkStrategy.FIXED;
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
        List<String> pieces = TextSplitSupport.chunkByFixedWindow(text, options.chunkSize(), options.chunkOverlap());
        List<ChunkDraft> drafts = new ArrayList<>(pieces.size());
        for (int i = 0; i < pieces.size(); i++) {
            String content = pieces.get(i);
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
                "固定字符滑窗切片",
                "按固定窗口步长和重叠区间切分，适合高度均质的纯文本场景",
                true,
                Map.of("strategies", List.of(ChunkStrategy.FIXED.name()))
        );
    }
}
