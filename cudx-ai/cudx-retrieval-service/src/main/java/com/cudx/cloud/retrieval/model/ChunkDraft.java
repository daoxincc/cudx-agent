package com.cudx.cloud.retrieval.model;

import com.cudx.cloud.retrieval.enums.ChunkType;

import java.util.List;
import java.util.Map;

/**
 * 切片与增强阶段产出的待入库切片草稿。
 *
 * @param chunkType        存储类型（STANDARD / PARENT / CHILD）
 * @param chunkIndex       切片顺序号（从 0 开始）
 * @param parentLocalIndex 所属父切片的局部序号（仅父子分块下的父/子切片使用，其余为空）
 * @param content          展示与大模型阅读用的纯净正文
 * @param indexContent     用于向量化与多语言词法建索的增强文本（可含文档名、章节面包屑、页码等）
 * @param tokenCount       近似 Token 数估算
 * @param headingPath      章节标题面包屑路径
 * @param pageNo           来源页码（可为空）
 * @param metadata         附加结构化元数据
 */
public record ChunkDraft(
        ChunkType chunkType,
        int chunkIndex,
        Integer parentLocalIndex,
        String content,
        String indexContent,
        int tokenCount,
        List<String> headingPath,
        Integer pageNo,
        Map<String, Object> metadata
) {

    /**
     * 返回用于建索的有效文本（若未单独增强则回退至 {@link #content}）。
     *
     * @return 有效建索文本
     */
    public String effectiveIndexContent() {
        return (indexContent != null && !indexContent.isBlank()) ? indexContent : content;
    }

    /**
     * 返回附加增强建索文本后的新草稿副本。
     *
     * @param enrichedIndexContent 增强后的建索文本
     * @param newTokenCount        重新估算的 Token 数
     * @return 新切片草稿
     */
    public ChunkDraft withIndexContent(String enrichedIndexContent, int newTokenCount) {
        return new ChunkDraft(
                chunkType, chunkIndex, parentLocalIndex, content,
                enrichedIndexContent, newTokenCount, headingPath, pageNo, metadata
        );
    }
}
