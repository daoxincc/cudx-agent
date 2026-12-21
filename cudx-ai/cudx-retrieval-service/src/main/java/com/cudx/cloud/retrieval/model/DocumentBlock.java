package com.cudx.cloud.retrieval.model;

import com.cudx.cloud.retrieval.enums.BlockType;

import java.util.List;
import java.util.Map;

/**
 * 文档中间表示（Document IR）中的单个结构化语义块。
 * <p>
 * 屏蔽 PDF / Word / Excel / PPT / Markdown / HTML 及未来外部版面解析引擎的格式差异，
 * 向上游切片与增强算子提供统一的层级路径、页码与表格表头元数据。
 *
 * @param orderIndex   块在原文档中的顺序编号（从 0 开始）
 * @param type         语义块类型
 * @param headingLevel 标题层级（0 表示非标题，1~6 表示一级至六级标题）
 * @param headingPath  当前块所属的章节标题面包屑路径
 * @param pageNo       来源页码或幻灯片编号（从 1 开始，无页概念时为空）
 * @param content      标准化正文内容（表格为 Markdown 表格文本）
 * @param tableHeaders 表格表头列集合（仅 {@link BlockType#TABLE} 有值，用于跨块复写表头）
 * @param extra        扩展元数据（如工作表名、代码语言、来源坐标等）
 */
public record DocumentBlock(
        int orderIndex,
        BlockType type,
        int headingLevel,
        List<String> headingPath,
        Integer pageNo,
        String content,
        List<String> tableHeaders,
        Map<String, Object> extra
) {

    /**
     * 构造普通非标题、无表格表头的语义块。
     *
     * @param orderIndex  顺序编号
     * @param type        语义块类型
     * @param headingPath 章节面包屑路径
     * @param content     块正文
     * @return 语义块实例
     */
    public static DocumentBlock ofText(int orderIndex, BlockType type, List<String> headingPath, String content) {
        return new DocumentBlock(orderIndex, type, 0, headingPath, null, content, List.of(), Map.of());
    }
}
