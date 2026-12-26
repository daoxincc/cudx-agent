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
 * @param defaultTopK        默认最终返回切片条数（1~20，调用方未显式传 topK 时生效）
 * @param rerankTopN         送入精排模型的候选池大小（0 或空表示按 topK 自动计算，1~50 为显式上限）
 * @param maxChunksPerDoc    文档级多样性重排第一轮单文档主切片配额（0 表示不限，1~10 为配额，默认 1）
 */
public record KbRetrievalConfig(
        Double vectorWeight,
        Double keywordWeight,
        Double minScoreThreshold,
        Integer adjacentWindow,
        Boolean enableRerank,
        Integer defaultTopK,
        Integer rerankTopN,
        Integer maxChunksPerDoc
) {

    /**
     * 兼容旧版 5 参数构造器（默认沿用系统 Top-K、精排池与单文档配额策略）。
     */
    public KbRetrievalConfig(Double vectorWeight,
                             Double keywordWeight,
                             Double minScoreThreshold,
                             Integer adjacentWindow,
                             Boolean enableRerank) {
        this(vectorWeight, keywordWeight, minScoreThreshold, adjacentWindow, enableRerank, null, null, null);
    }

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
                false,
                RagConstants.DEFAULT_TOP_K,
                RagConstants.DEFAULT_RERANK_TOP_N,
                RagConstants.DIVERSITY_PRIMARY_PER_DOC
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

    /** 获取合法的默认最终返回条数 Top-K（1~20）。 */
    public int resolvedDefaultTopK() {
        int k = (defaultTopK != null && defaultTopK > 0) ? defaultTopK : RagConstants.DEFAULT_TOP_K;
        return Math.max(1, Math.min(RagConstants.MAX_TOP_K, k));
    }

    /**
     * 解析生效的精排候选池大小（Rerank Top-N）：
     * <ul>
     *     <li>若显式配置了正整数 {@code rerankTopN}，则约束在 {@code [topK, MAX_RERANK_TOP_N]}；</li>
     *     <li>若未配置或为 {@code 0}（自动模式），则按 {@code max(topK * 3, MIN_CANDIDATE_LIMIT)} 且不超过上限计算。</li>
     * </ul>
     *
     * @param topK 本次检索最终返回条数
     * @return 生效的精排候选池大小
     */
    public int resolvedRerankTopN(int topK) {
        int safeTopK = Math.max(1, topK);
        if (rerankTopN != null && rerankTopN > 0) {
            return Math.max(safeTopK, Math.min(rerankTopN, RagConstants.MAX_RERANK_TOP_N));
        }
        int autoPool = Math.max(safeTopK * RagConstants.AUTO_RERANK_POOL_MULTIPLIER, RagConstants.MIN_CANDIDATE_LIMIT);
        return Math.min(autoPool, RagConstants.MAX_RERANK_TOP_N);
    }

    /**
     * 解析生效的单文档主切片配额（{@code 0} 表示不限制，{@code 1~10} 为每篇文档第一轮最大席位）。
     */
    public int resolvedMaxChunksPerDoc() {
        if (maxChunksPerDoc == null) {
            return RagConstants.DIVERSITY_PRIMARY_PER_DOC;
        }
        if (maxChunksPerDoc <= 0) {
            return 0;
        }
        return Math.min(maxChunksPerDoc, RagConstants.MAX_CHUNKS_PER_DOC_CAP);
    }
}
