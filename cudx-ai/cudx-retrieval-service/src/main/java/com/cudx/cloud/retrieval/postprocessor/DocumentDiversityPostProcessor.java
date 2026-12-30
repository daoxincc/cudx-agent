package com.cudx.cloud.retrieval.postprocessor;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 文档级多样性重排后处理器（Soft Per-Document Cap）。
 * <p>
 * 在精排与阈值过滤之后、邻接扩展与 TopK 截断之前执行：
 * <ul>
 *     <li>绝对锁定 Top-1 冠军切片，保障 Hit@1 与 MRR 零回退；</li>
 *     <li>第一轮按得分降序为每篇文档优先保留 1 个最高分主切片，避免单篇文档多个切片霸占 Top-K 坑位挤掉多跳互补证据；</li>
 *     <li>将同文档其余高分切片按原得分顺延追加在主池之后，确保单文档/少文档知识库仍可自动补满 Top-K，不丢失任何通过阈值的候选。</li>
 * </ul>
 */
@Component
public class DocumentDiversityPostProcessor implements RetrievalPostProcessor {

    @Override
    public String code() {
        return RagConstants.POST_PROCESSOR_DOC_DIVERSITY;
    }

    @Override
    public int order() {
        return 25;
    }

    @Override
    public List<ScoredChunk> process(List<ScoredChunk> candidates, RetrievalContext context) {
        if (candidates == null || candidates.size() <= RagConstants.DIVERSITY_MIN_CANDIDATES) {
            return candidates == null ? List.of() : candidates;
        }
        KbRetrievalConfig cfg = context != null && context.retrievalConfig() != null
                ? context.retrievalConfig()
                : KbRetrievalConfig.defaults();
        int maxPerDoc = cfg.resolvedMaxChunksPerDoc();
        if (maxPerDoc <= 0) {
            return candidates;
        }

        List<ScoredChunk> primary = new ArrayList<>(candidates.size());
        List<ScoredChunk> overflow = new ArrayList<>();
        Map<String, Integer> docCounts = new HashMap<>(candidates.size() * 2);

        for (ScoredChunk chunk : candidates) {
            String docKey = resolveDocKey(chunk);
            int existingCount = docCounts.getOrDefault(docKey, 0);
            if (existingCount < maxPerDoc) {
                primary.add(chunk);
                docCounts.put(docKey, existingCount + 1);
            } else {
                overflow.add(chunk);
            }
        }

        if (overflow.isEmpty()) {
            return candidates;
        }

        List<ScoredChunk> reordered = new ArrayList<>(candidates.size());
        reordered.addAll(primary);
        reordered.addAll(overflow);
        return reordered;
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.POST_PROCESSOR.name(),
                code(),
                "文档级多样性重排",
                "软性控制单文档在 Top-K 中的主切片配额，避免单文档占坑挤掉多跳互补证据，同时在少文档场景自动顺延补齐",
                true,
                Map.of(
                        "order", order(),
                        "primaryPerDoc", RagConstants.DIVERSITY_PRIMARY_PER_DOC
                )
        );
    }

    /**
     * 解析文档聚合键（无 docId 时退化为 chunkId 以保持独立性）。
     *
     * @param chunk 候选切片对象
     * @return 文档级聚合键
     */
    private String resolveDocKey(ScoredChunk chunk) {
        if (chunk.getDocId() != null && !chunk.getDocId().isBlank()) {
            return chunk.getDocId();
        }
        return chunk.getChunkId() != null ? chunk.getChunkId() : String.valueOf(System.identityHashCode(chunk));
    }
}
