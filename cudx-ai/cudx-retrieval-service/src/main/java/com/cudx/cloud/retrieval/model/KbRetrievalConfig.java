package com.cudx.cloud.retrieval.model;

import com.cudx.cloud.retrieval.constant.RagConstants;

/**
 * 知识库在线检索与精排结构化配置，持久化于 {@code knowledge_base.retrieval_config} JSONB 列。
 *
 * @param vectorWeight       语义向量召回权重（0~1）
 * @param keywordWeight      多语言词法召回权重（0~1）
 * @param minScoreThreshold  最低相关性得分阈值（0~1，低于该值的候选将被过滤）
 * @param adjacentWindow     命中切片前后邻接窗口扩展半径（0~2，仅对标准切片生效）
 * @param enableRerank       默认是否启用精排模型
 */
public record KbRetrievalConfig(
        Double vectorWeight,
        Double keywordWeight,
        Double minScoreThreshold,
        Integer adjacentWindow,
        Boolean enableRerank
) {

    /**
     * 返回默认检索配置。
     *
     * @return 默认检索配置
     */
    public static KbRetrievalConfig defaults() {
        return new KbRetrievalConfig(
                RagConstants.DEFAULT_VECTOR_WEIGHT,
                RagConstants.DEFAULT_KEYWORD_WEIGHT,
                RagConstants.DEFAULT_MIN_SCORE_THRESHOLD,
                RagConstants.DEFAULT_ADJACENT_WINDOW,
                false
        );
    }

    /** 获取归一化安全范围内的语义权重。 */
    public double resolvedVectorWeight() {
        double v = vectorWeight != null ? vectorWeight : RagConstants.DEFAULT_VECTOR_WEIGHT;
        return Math.max(0.0, Math.min(1.0, v));
    }

    /** 获取归一化安全范围内的词法权重。 */
    public double resolvedKeywordWeight() {
        double k = keywordWeight != null ? keywordWeight : RagConstants.DEFAULT_KEYWORD_WEIGHT;
        return Math.max(0.0, Math.min(1.0, k));
    }

    /** 获取合法的最低相关性得分阈值（0~1）。 */
    public double resolvedMinScoreThreshold() {
        double t = minScoreThreshold != null ? minScoreThreshold : RagConstants.DEFAULT_MIN_SCORE_THRESHOLD;
        return Math.max(0.0, Math.min(1.0, t));
    }

    /** 获取合法的邻接窗口扩展半径（0~2）。 */
    public int resolvedAdjacentWindow() {
        int w = adjacentWindow != null ? adjacentWindow : RagConstants.DEFAULT_ADJACENT_WINDOW;
        return Math.max(0, Math.min(RagConstants.MAX_ADJACENT_WINDOW, w));
    }

    /** 是否默认开启精排。 */
    public boolean rerankEnabled() {
        return Boolean.TRUE.equals(enableRerank);
    }
}
