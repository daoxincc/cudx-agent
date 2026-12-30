package com.cudx.cloud.retrieval.constant;

/**
 * RAG 评测与错误分析领域常量集合。
 */
public final class RagEvalConstants {

    /** 禁止外部实例化常量类。 */
    private RagEvalConstants() {
    }

    /** 默认采集保存的 Top-N 候选条数 */
    public static final int DEFAULT_TRACE_TOP_N = 20;
    /** 最小采集候选条数 */
    public static final int MIN_TRACE_TOP_N = 5;
    /** 最大采集候选条数 */
    public static final int MAX_TRACE_TOP_N = 50;
    /** 评测默认最终评估截断 Top-K */
    public static final int DEFAULT_EVAL_TOP_K = 10;
    /** 评测单路召回候选池最小下限（确保覆盖 Top-20 追踪） */
    public static final int MIN_EVAL_CANDIDATE_LIMIT = 40;
    /** 评测虚拟线程受控并发度（避免触发外部 Embedding / Rerank 限流） */
    public static final int EVAL_CONCURRENCY = 4;
    /** 候选正文摘要保存最大字符数 */
    public static final int CANDIDATE_SNIPPET_MAX_CHARS = 600;
    /** 触发“疑似标注问题”的高精排分阈值 */
    public static final double SUSPECTED_NOISE_RERANK_SCORE = 0.70D;
    /** 触发“疑似标注问题”的最高检查排名（Top-3） */
    public static final int SUSPECTED_NOISE_MAX_RANK = 3;
    /** 相关性标签：不相关 */
    public static final int RELEVANCE_IRRELEVANT = 0;
    /** 相关性标签：相关（正例） */
    public static final int RELEVANCE_RELEVANT = 1;
    /** 指标计算截断档位：Hit@1 */
    public static final int METRIC_K_1 = 1;
    /** 指标计算截断档位：Hit@5 */
    public static final int METRIC_K_5 = 5;
    /** 指标计算截断档位：Recall/MRR/NDCG@10 */
    public static final int METRIC_K_10 = 10;
    /** 评测进度批量落库步长 */
    public static final int PROGRESS_FLUSH_STEP = 5;
}
