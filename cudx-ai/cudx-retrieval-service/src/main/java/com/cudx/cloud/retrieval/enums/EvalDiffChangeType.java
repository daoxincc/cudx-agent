package com.cudx.cloud.retrieval.enums;

/**
 * RAG 评测 A/B 实验单条 Query 指标变化类型枚举。
 */
public enum EvalDiffChangeType {

    /** 目标实验相比基准实验有明显提升。 */
    IMPROVED,

    /** 目标实验相比基准实验出现退化。 */
    REGRESSED,

    /** 目标实验与基准实验指标持平。 */
    UNCHANGED
}
