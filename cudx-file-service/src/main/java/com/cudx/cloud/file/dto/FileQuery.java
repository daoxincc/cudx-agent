package com.cudx.cloud.file.dto;

import lombok.Data;

/**
 * 文件元数据分页检索条件。
 */
@Data
public class FileQuery {

    /**
     * 关键字（按原始文件名、对象路径或上传人模糊匹配）。
     */
    private String keyword;

    /**
     * 业务分类过滤。
     */
    private String bizType;

    /**
     * 业务单据 ID 过滤。
     */
    private String bizId;

    /**
     * 访问级别过滤（{@code PUBLIC} / {@code PRIVATE}）。
     */
    private String accessLevel;

    /**
     * 当前页码（从 1 开始）。
     */
    private Integer page = 1;

    /**
     * 每页条数。
     */
    private Integer pageSize = 20;
}
