package com.cudx.cloud.retrieval.dto;

import lombok.Data;

/**
 * 评测集 Query 条目分页查询参数对象。
 */
@Data
public class EvalQueryPageQuery {

    /** 问句或标注关键字 */
    private String keyword;
    /** 是否域外拒答题（可选） */
    private Boolean ood;
    /** 页码（从 1 开始） */
    private int page = 1;
    /** 每页条数 */
    private int size = 20;
}
