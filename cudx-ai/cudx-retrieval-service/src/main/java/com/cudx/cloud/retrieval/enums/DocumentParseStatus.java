package com.cudx.cloud.retrieval.enums;

/**
 * 知识库文档解析与向量化状态枚举。
 */
public enum DocumentParseStatus {

    /** 待解析。 */
    PENDING,

    /** 正在解析与向量化。 */
    PARSING,

    /** 解析完成并可供检索。 */
    READY,

    /** 解析或向量化失败。 */
    FAILED,

    /** 文档在解析或建索过程中已被删除。 */
    DELETED
}
