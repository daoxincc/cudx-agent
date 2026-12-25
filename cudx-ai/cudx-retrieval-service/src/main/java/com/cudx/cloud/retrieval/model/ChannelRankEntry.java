package com.cudx.cloud.retrieval.model;

/**
 * 单路召回或融合阶段的轻量化排名索引条目，用于追踪未进入 Top-20 的 Gold 正例去向。
 *
 * @param docId   文档 ID
 * @param docName 文档文件名
 * @param chunkId 切片 ID
 * @param rank    该通道内排名（1-based）
 * @param score   该通道内得分
 */
public record ChannelRankEntry(
        String docId,
        String docName,
        String chunkId,
        int rank,
        double score
) {}
