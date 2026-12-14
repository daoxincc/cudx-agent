package com.cudx.cloud.api.retrieval.dto;

/**
 * 检索来源引用 DTO，用于统一描述知识库文档切片或联网网页来源。
 * <p>
 * 由 {@code cudx-retrieval-service} 产出，经 {@code cudx-agent-runtime} 通过 SSE {@code citation} 事件推送至前端展示。
 *
 * @param id            引用唯一标识（如 chunkId 或网页序号）
 * @param sourceType    来源类型：{@code DOC}（本地文档）或 {@code WEB}（联网网页）
 * @param title         文档名或网页标题
 * @param urlOrFileName 网页 URL 或文档文件名
 * @param snippet       命中的核心摘要片段
 * @param score         综合相关度得分（RRF / 向量相似度）
 */
public record CitationItem(
        String id,
        String sourceType,
        String title,
        String urlOrFileName,
        String snippet,
        double score
) {
}
