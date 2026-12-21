package com.cudx.cloud.retrieval.enums;

/**
 * 文档中间表示（Document IR）语义块类型枚举。
 */
public enum BlockType {

    /** 章节标题。 */
    HEADING,

    /** 普通正文段落。 */
    PARAGRAPH,

    /** 结构化表格（统一转为 Markdown 表格，保留表头元信息）。 */
    TABLE,

    /** 代码块（切片阶段原子保护，禁止截断）。 */
    CODE,

    /** 有序或无序列表项。 */
    LIST,

    /** 文档内嵌图片的文字描述或 OCR 结果（预留多模态/外部解析扩展）。 */
    IMAGE_DESC
}
