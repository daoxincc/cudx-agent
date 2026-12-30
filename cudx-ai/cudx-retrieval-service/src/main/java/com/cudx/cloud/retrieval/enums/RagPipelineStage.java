package com.cudx.cloud.retrieval.enums;

/**
 * RAG 管线扩展算子所属阶段枚举。
 */
public enum RagPipelineStage {

    /** 文档解析阶段。 */
    PARSER,

    /** 文档切块阶段。 */
    CHUNKER,

    /** 切片上下文增强阶段。 */
    ENRICHER,

    /** 多语言分词与词元处理阶段。 */
    TOKENIZER,

    /** 查询意图路由与改写阶段。 */
    ROUTER,

    /** 候选片段召回阶段。 */
    RETRIEVER,

    /** 多路召回融合排序阶段。 */
    FUSION,

    /** 检索结果后处理阶段。 */
    POST_PROCESSOR
}
