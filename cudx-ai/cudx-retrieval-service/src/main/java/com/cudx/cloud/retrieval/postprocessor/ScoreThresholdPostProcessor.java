package com.cudx.cloud.retrieval.postprocessor;

import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 最低相关性得分阈值截断后处理器。
 * <p>
 * 过滤最终综合得分低于 {@code minScoreThreshold} 的低质量噪声候选，防止无关片段干扰大模型生成导致幻觉。
 */
@Component
public class ScoreThresholdPostProcessor implements RetrievalPostProcessor {

    private static final String CODE = "SCORE_THRESHOLD";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public List<ScoredChunk> process(List<ScoredChunk> candidates, RetrievalContext context) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        KbRetrievalConfig cfg = context.retrievalConfig() != null ? context.retrievalConfig() : KbRetrievalConfig.defaults();
        double threshold = cfg.resolvedMinScoreThreshold();
        if (threshold <= 0.0) {
            return candidates;
        }
        return candidates.stream()
                .filter(c -> c.getFinalScore() >= threshold)
                .toList();
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                "POST_PROCESSOR",
                CODE,
                "相关性阈值过滤",
                "过滤综合得分低于阈值的低相关候选片段，降低无关噪声干扰",
                true,
                Map.of("order", order())
        );
    }
}
