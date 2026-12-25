package com.cudx.cloud.retrieval.model;

/**
 * 单个标注正例（Gold 文档）在各检索阶段的去向追踪记录。
 *
 * @param goldKey       正例标识（文档 ID 或文档名）
 * @param docId         匹配到的知识库文档 ID（可为空）
 * @param docName       匹配到的知识库文档名
 * @param vectorRank    向量路最佳排名（未命中为 null）
 * @param vectorScore   向量路最佳得分（未命中为 null）
 * @param lexicalRank   词法路最佳排名（未命中为 null）
 * @param lexicalScore  词法路最佳得分（未命中为 null）
 * @param fusedRank     融合后最佳排名（未命中为 null）
 * @param fusedScore    融合后最佳得分（未命中为 null）
 * @param finalRank     精排后（阈值过滤前）最佳排名（未进入 Top-N 为 null）
 * @param rerankScore   精排最佳得分（可为空）
 * @param passedThreshold 是否通过阈值过滤
 * @param inFinalTopK   是否进入最终 Top-K 输出
 */
public record GoldDocTrace(
        String goldKey,
        String docId,
        String docName,
        Integer vectorRank,
        Double vectorScore,
        Integer lexicalRank,
        Double lexicalScore,
        Integer fusedRank,
        Double fusedScore,
        Integer finalRank,
        Double rerankScore,
        boolean passedThreshold,
        boolean inFinalTopK
) {}
