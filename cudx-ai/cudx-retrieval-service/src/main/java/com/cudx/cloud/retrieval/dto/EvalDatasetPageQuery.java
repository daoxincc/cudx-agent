package com.cudx.cloud.retrieval.dto;

import lombok.Data;

import java.util.UUID;

/**
 * 评测集分页查询参数对象。
 */
@Data
public class EvalDatasetPageQuery {

    /** 所属知识库 ID（可选筛选） */
    private UUID kbId;
    /** 评测集名称关键字（可选） */
    private String keyword;
    /** 页码（从 1 开始） */
    private int page = 1;
    /** 每页条数 */
    private int size = 20;
}
