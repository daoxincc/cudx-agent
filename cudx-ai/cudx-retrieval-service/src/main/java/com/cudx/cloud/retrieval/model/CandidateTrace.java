package com.cudx.cloud.retrieval.model;

/**
 * 单条候选切片在全链路检索中的采样打分与标注快照（用于 Top-20 错误归因透视）。
 *
 * @param chunkId             切片 ID
 * @param docId               文档 ID
 * @param docName             文档文件名
 * @param chunkIndex          切片序号
 * @param headingPath         章节标题路径
 * @param snippet             切片摘要正文
 * @param vectorScore         向量路原始相似度分数（未命中为 null）
 * @param vectorRank          向量路排名（1-based，未命中为 null）
 * @param lexicalScore        词法/全文路原始分数（未命中为 null）
 * @param lexicalRank         词法/全文路排名（1-based，未命中为 null）
 * @param fusedScore          融合后归一化分数
 * @param fusedRank           融合后排名（1-based）
 * @param rerankScore         Reranker 精排分数（未启用精排时为 null）
 * @param finalScore          最终排序得分
 * @param finalRank           最终排名（1-based）
 * @param passedThreshold     是否通过相关性阈值过滤
 * @param inFinalTopK         是否进入最终 Top-K 输出
 * @param relevanceLabel      评测集原始相关性标签（0=不相关，1=相关）
 * @param humanRelevanceLabel 人工复核修正后的相关性标签（未修改时为 null）
 */
public record CandidateTrace(
        String chunkId,
        String docId,
        String docName,
        int chunkIndex,
        String headingPath,
        String snippet,
        Double vectorScore,
        Integer vectorRank,
        Double lexicalScore,
        Integer lexicalRank,
        Double fusedScore,
        Integer fusedRank,
        Double rerankScore,
        Double finalScore,
        int finalRank,
        boolean passedThreshold,
        boolean inFinalTopK,
        int relevanceLabel,
        Integer humanRelevanceLabel
) {

    /**
     * 获取当前生效的相关性标签（优先人工复核标签，否则取评测集原始标注）。
     *
     * @return 生效的相关性标签（0 或 1）
     */
    public int effectiveRelevance() {
        return humanRelevanceLabel != null ? humanRelevanceLabel : relevanceLabel;
    }

    /**
     * 派生更新人工复核标签后的候选副本。
     *
     * @param newHumanLabel 新的人工相关性标签（null 表示恢复原始标注）
     * @return 更新后的候选副本
     */
    public CandidateTrace withHumanRelevanceLabel(Integer newHumanLabel) {
        return new CandidateTrace(
                chunkId, docId, docName, chunkIndex, headingPath, snippet,
                vectorScore, vectorRank, lexicalScore, lexicalRank,
                fusedScore, fusedRank, rerankScore, finalScore, finalRank,
                passedThreshold, inFinalTopK, relevanceLabel, newHumanLabel
        );
    }

    /**
     * 派生更新原始相关性标签后的候选副本。
     *
     * @param newRelevanceLabel 新的原始相关性标签
     * @return 更新后的候选副本
     */
    public CandidateTrace withRelevanceLabel(int newRelevanceLabel) {
        return new CandidateTrace(
                chunkId, docId, docName, chunkIndex, headingPath, snippet,
                vectorScore, vectorRank, lexicalScore, lexicalRank,
                fusedScore, fusedRank, rerankScore, finalScore, finalRank,
                passedThreshold, inFinalTopK, newRelevanceLabel, humanRelevanceLabel
        );
    }
}
