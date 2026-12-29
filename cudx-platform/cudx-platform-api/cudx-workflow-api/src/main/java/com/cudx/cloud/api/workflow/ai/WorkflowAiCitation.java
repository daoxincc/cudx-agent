package com.cudx.cloud.api.workflow.ai;

/**
 * 工作流 AI 节点最小检索引用 DTO。
 * <p>
 * 仅保留工作流上下文落盘所需的最小字段，兼容 AI 运行时统一响应的引用结构。
 *
 * @param title         文档名或网页标题
 * @param urlOrFileName 网页 URL 或文档文件名
 * @param snippet       命中的核心摘要片段
 * @param score         综合相关度得分
 */
public record WorkflowAiCitation(
        String title,
        String urlOrFileName,
        String snippet,
        double score
) {
}
