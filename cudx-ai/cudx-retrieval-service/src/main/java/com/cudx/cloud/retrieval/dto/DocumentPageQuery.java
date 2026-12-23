package com.cudx.cloud.retrieval.dto;

import lombok.Data;

/**
 * 知识库文档分页查询参数。
 */
@Data
public class DocumentPageQuery {

    /** 文件名关键词（忽略大小写模糊匹配） */
    private String keyword;

    /** 解析状态过滤（PENDING / PARSING / READY / FAILED） */
    private String parseStatus;

    /** 文件扩展名过滤（如 pdf / docx / md / txt） */
    private String fileType;

    /** 当前页码（从 1 开始，默认 1） */
    private Integer pageNum = 1;

    /** 每页条数（默认 10，最大 100） */
    private Integer pageSize = 10;
}
