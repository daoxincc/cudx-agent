package com.cudx.cloud.retrieval.dto;

import lombok.Data;

/**
 * 单轮实验 Query 评测明细分页查询参数对象。
 */
@Data
public class EvalResultPageQuery {

    /** 按错因类型筛选（匹配生效归因：优先人工归因否则自动归因） */
    private String errorType;
    /** 是否仅看域外题 / 常规题 */
    private Boolean ood;
    /** 是否已人工复核 */
    private Boolean reviewed;
    /** 问句关键词 */
    private String keyword;
    /** 页码（从 1 开始） */
    private int page = 1;
    /** 每页条数 */
    private int size = 20;
}
