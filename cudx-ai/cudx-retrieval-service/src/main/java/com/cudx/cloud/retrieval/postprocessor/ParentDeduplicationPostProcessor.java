package com.cudx.cloud.retrieval.postprocessor;

import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 父子分块同父去重后处理器。
 * <p>
 * 当同一父块下的多个子块同时命中时，仅保留得分最高的子块及其完整父块上下文，避免向大模型重复注入大段相同内容。
 */
@Component
public class ParentDeduplicationPostProcessor implements RetrievalPostProcessor {

    private static final String CODE = "PARENT_DEDUP";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public Stage stage() {
        return Stage.PRE_RERANK;
    }

    @Override
    public List<ScoredChunk> process(List<ScoredChunk> candidates, RetrievalContext context) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Map<String, ScoredChunk> deduped = new LinkedHashMap<>();
        for (ScoredChunk chunk : candidates) {
            String key;
            if (chunk.isParentChild()) {
                if (chunk.getParentChunkId() != null && !chunk.getParentChunkId().isBlank()) {
                    key = "PID:" + chunk.getParentChunkId();
                } else if (chunk.getParentIndex() != null) {
                    key = chunk.getDocId() + "#P" + chunk.getParentIndex();
                } else {
                    key = chunk.getChunkId();
                }
            } else {
                key = chunk.getChunkId();
            }
            deduped.putIfAbsent(key, chunk);
        }
        return new ArrayList<>(deduped.values());
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.POST_PROCESSOR.name(),
                CODE,
                "父子上下文去重",
                "同一父块命中多个子块时保留最高分结果，避免上下文重复膨胀",
                true,
                Map.of("order", order())
        );
    }
}
