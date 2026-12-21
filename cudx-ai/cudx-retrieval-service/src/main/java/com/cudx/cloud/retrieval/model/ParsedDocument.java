package com.cudx.cloud.retrieval.model;

import java.util.List;
import java.util.Map;

/**
 * 结构化文档解析中间表示（Document IR）根对象。
 *
 * @param fileName    原始文件名
 * @param fileType    标准化文件扩展类型（小写）
 * @param parserCode  实际执行的解析器编码
 * @param totalPages  文档总页数或幻灯片数（无分页概念时为 0）
 * @param docMetadata 文档级元数据
 * @param blocks      按原文顺序排列的结构化语义块列表
 */
public record ParsedDocument(
        String fileName,
        String fileType,
        String parserCode,
        int totalPages,
        Map<String, Object> docMetadata,
        List<DocumentBlock> blocks
) {

    /**
     * 将全部语义块按顺序拼接为可读纯文本（兼容传统纯文本消费场景）。
     *
     * @return 规范化后的完整文本
     */
    public String toPlainText() {
        if (blocks == null || blocks.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (DocumentBlock block : blocks) {
            if (block.content() == null || block.content().isBlank()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append("\n\n");
            }
            sb.append(block.content().trim());
        }
        return sb.toString();
    }
}
