package com.cudx.cloud.retrieval.chunker;

import com.cudx.cloud.retrieval.constant.RagConstants;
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
 * 父子分块策略（{@link ChunkStrategy#PARENT_CHILD}）。
 * <p>
 * 复用结构感知切片先切出大粒度父块（{@link ChunkType#PARENT}）承载完整上下文，
 * 再将每个父块细分为小粒度子块（{@link ChunkType#CHILD}）用于高精度向量与词法建索；
 * 父块与子块解耦存储，通过 {@code parent_chunk_id} 关联，彻底避免子块元数据冗余复制父块全文。
 */
@Component
public class ParentChildChunkingStrategy implements ChunkingStrategy {

    private final StructureAwareChunkingStrategy structureChunker;
    private final TextTokenizer tokenizer;

    /**
     * 构造父子分块策略。
     *
     * @param structureChunker 结构感知切片策略
     * @param tokenizer        多语言分词与 Token 估算器
     */
    public ParentChildChunkingStrategy(StructureAwareChunkingStrategy structureChunker, TextTokenizer tokenizer) {
        this.structureChunker = structureChunker;
        this.tokenizer = tokenizer;
    }

    @Override
    public String code() {
        return ChunkStrategy.PARENT_CHILD.name();
    }

    @Override
    public boolean supports(ChunkStrategy strategy) {
        return strategy == ChunkStrategy.PARENT_CHILD;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkOptions options) {
        if (document == null || document.blocks() == null || document.blocks().isEmpty()) {
            return List.of();
        }
        int baseSize = TextSplitSupport.safeChunkSize(options.chunkSize());
        int parentSize = Math.max(baseSize * 2, RagConstants.MIN_PARENT_CHUNK_SIZE);
        int parentOverlap = Math.min(Math.max(options.chunkOverlap(), RagConstants.MIN_PARENT_OVERLAP), parentSize / 4);
        int childSize = Math.max(RagConstants.MIN_CHUNK_SIZE, Math.min(baseSize / 2, RagConstants.MAX_CHILD_CHUNK_SIZE));
        int childOverlap = Math.min(Math.max(options.chunkOverlap() / 2, RagConstants.MIN_CHILD_OVERLAP), childSize / 3);

        ChunkOptions parentOpts = new ChunkOptions(
                ChunkStrategy.RECURSIVE, parentSize, parentOverlap, null, options.ingestionConfig()
        );
        List<ChunkDraft> parentDrafts = structureChunker.chunk(document, parentOpts);
        List<ChunkDraft> result = new ArrayList<>();
        int childGlobalIdx = 0;

        for (int pIdx = 0; pIdx < parentDrafts.size(); pIdx++) {
            ChunkDraft parentBase = parentDrafts.get(pIdx);
            Map<String, Object> parentMeta = new LinkedHashMap<>(parentBase.metadata());
            parentMeta.put("chunkMode", ChunkStrategy.PARENT_CHILD.name());
            parentMeta.put("parentIndex", pIdx);

            result.add(new ChunkDraft(
                    ChunkType.PARENT,
                    pIdx,
                    pIdx,
                    parentBase.content(),
                    parentBase.content(),
                    tokenizer.estimateTokens(parentBase.content()),
                    parentBase.headingPath(),
                    parentBase.pageNo(),
                    parentMeta
            ));

            List<String> children = TextSplitSupport.chunkRecursively(parentBase.content(), childSize, childOverlap);
            if (children.isEmpty()) {
                children = List.of(parentBase.content());
            }
            for (String childText : children) {
                Map<String, Object> childMeta = new LinkedHashMap<>(parentBase.metadata());
                childMeta.put("chunkMode", ChunkStrategy.PARENT_CHILD.name());
                childMeta.put("parentIndex", pIdx);
                result.add(new ChunkDraft(
                        ChunkType.CHILD,
                        childGlobalIdx++,
                        pIdx,
                        childText,
                        childText,
                        tokenizer.estimateTokens(childText),
                        parentBase.headingPath(),
                        parentBase.pageNo(),
                        childMeta
                ));
            }
        }
        return result;
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.CHUNKER.name(),
                code(),
                "父子层级分块（小块检索·大块召回）",
                "按大窗口保留完整父上下文，以细粒度子块建索，命中后自动关联回溯完整父块",
                true,
                Map.of("strategies", List.of(ChunkStrategy.PARENT_CHILD.name()))
        );
    }
}
