package com.cudx.cloud.retrieval.enums;

/**
 * RAG 检索评测实验异步运行状态枚举。
 */
public enum EvalRunStatus {

    /** 排队等待执行 */
    PENDING,
    /** 正在并发执行检索与采样 */
    RUNNING,
    /** 全部 Query 评测完成 */
    COMPLETED,
    /** 人工主动取消 */
    CANCELLED,
    /** 执行过程中出现未恢复异常 */
    FAILED
}
