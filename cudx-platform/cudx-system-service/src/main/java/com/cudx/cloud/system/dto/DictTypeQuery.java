package com.cudx.cloud.system.dto;

import lombok.Data;

/**
 * 字典类型分页查询参数。
 */
@Data
public class DictTypeQuery {
    private String keyword;
    private String status;
    private long pageNum = 1;
    private long pageSize = 20;
}
