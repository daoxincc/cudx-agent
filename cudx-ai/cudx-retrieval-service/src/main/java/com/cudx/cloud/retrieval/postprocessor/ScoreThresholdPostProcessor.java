package com.cudx.cloud.retrieval.postprocessor;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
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
 * 过滤最终综合得分低于 {@code minScoreThreshold} 的低质量噪声候选，防止无关片段干扰大模型生成导致幻觉；
 * 同时在精排生效且查询为极短词（如电商/术语短语）时自动应用平滑动态下限，避免短词正样本被偏高阈值误杀。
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
        double configuredThreshold = cfg.resolvedMinScoreThreshold();
        if (configuredThreshold <= 0.0) {
            return candidates;
        }
        boolean rerankApplied = candidates.stream().anyMatch(c -> c.getRerankScore() != null);
        double effectiveThreshold = resolveEffectiveThreshold(configuredThreshold, context.query(), rerankApplied);
        return candidates.stream()
                .filter(c -> c.getFinalScore() >= effectiveThreshold)
                .toList();
    }

    /**
     * 计算生效的得分截断阈值：在精排生效且查询为极短词时，对标准区间阈值做平滑衰减并严守防幻觉底线。
     */
    double resolveEffectiveThreshold(double configuredThreshold, String query, boolean rerankApplied) {
        if (!rerankApplied
                || configuredThreshold <= RagConstants.SHORT_QUERY_RERANK_THRESHOLD_FLOOR
                || configuredThreshold > RagConstants.SHORT_QUERY_RERANK_ADAPT_MAX_THRESHOLD) {
            return configuredThreshold;
        }
        int effectiveChars = countEffectiveChars(query);
        if (effectiveChars <= 0 || effectiveChars > RagConstants.SHORT_QUERY_MAX_EFFECTIVE_CHARS) {
            return configuredThreshold;
        }
        double decayed = configuredThreshold * RagConstants.SHORT_QUERY_RERANK_DECAY_FACTOR;
        return Math.max(RagConstants.SHORT_QUERY_RERANK_THRESHOLD_FLOOR, decayed);
    }

    /**
     * 统计查询中剔除空白与标点后的有效字母/数字/汉字字符数。
     *
     * @param query 原始查询文本
     * @return 有效字符数量
     */
    private int countEffectiveChars(String query) {
        if (query == null || query.isBlank()) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < query.length(); i++) {
            if (Character.isLetterOrDigit(query.charAt(i))) {
                count++;
            }
        }
        return count;
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.POST_PROCESSOR.name(),
                CODE,
                "相关性阈值过滤",
                "过滤综合得分低于阈值的低相关候选片段，并支持精排短词动态阈值防误杀",
                true,
                Map.of(
                        "order", order(),
                        "shortQueryMaxChars", RagConstants.SHORT_QUERY_MAX_EFFECTIVE_CHARS,
                        "shortQueryFloor", RagConstants.SHORT_QUERY_RERANK_THRESHOLD_FLOOR
                )
        );
    }
}
