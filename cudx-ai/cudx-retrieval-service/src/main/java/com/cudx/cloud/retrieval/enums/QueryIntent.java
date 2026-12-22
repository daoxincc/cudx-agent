package com.cudx.cloud.retrieval.enums;

/**
 * 检索查询意图分类枚举（用于驱动查询路由、权重自适应、精排开关与多跳拆解）。
 */
public enum QueryIntent {

    /** 标准自然语言问答（默认满血混合检索 + 精排） */
    STANDARD_QA,

    /** 极短词、型号编码、代码标识符或专业术语（适度提升词法权重并触发短词动态阈值） */
    SHORT_KEYWORD,

    /** 非问答形态长段落（如续写导语、长摘要、文档查重：稳健混合召回并智能跳过 Cross-Encoder 精排） */
    NON_QA_LONG_PASSAGE,

    /** 复合多跳/多子句并列问题（自动拆解为原子子查询并发召回后再统一融合与精排） */
    COMPLEX_MULTI_HOP
}
