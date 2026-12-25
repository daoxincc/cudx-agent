package com.cudx.cloud.retrieval.enums;

/**
 * RAG 单条 Query 检索错误分析自动与人工归因分类枚举。
 */
public enum EvalErrorType {

    /** 常规题命中达标或域外题正确拒答 */
    PASS,
    /** 向量路与全文路均未召回正例 */
    RECALL_MISS,
    /** 单路召回命中但在融合截断至 Top-N 时被挤掉 */
    FUSION_DROP,
    /** 正例进入 Top-N 候选池但重排后跌出 Top-K 或未排前列 */
    RANKING_ERROR,
    /** 正例排在前列但低于相关性阈值被过滤 */
    THRESHOLD_ERROR,
    /** 域外拒答题高于阈值错误返回候选 */
    OOD_FALSE_POSITIVE,
    /** Top-3 出现高精排分负例，疑似漏标或重复文档 */
    SUSPECTED_LABEL_NOISE,
    /** 人工复核确认为标注遗漏或错误 */
    LABEL_ISSUE
}
