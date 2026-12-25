package com.cudx.cloud.retrieval.dto;

import lombok.Data;

import java.util.UUID;

/**
 * 评测实验批次分页查询参数对象。
 */
@Data
public class EvalRunPageQuery {

    /** 评测集 ID（可选） */
    private UUID datasetId;
    /** 知识库 ID（可选） */
    private UUID kbId;
    /** 实验状态筛选（可选） */
    private String status;
    /** 页码（从 1 开始） */
    private int page = 1;
    /** 每页条数 */
    private int size = 20;
}
