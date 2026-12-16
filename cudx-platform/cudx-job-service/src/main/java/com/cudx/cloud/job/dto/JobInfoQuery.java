package com.cudx.cloud.job.dto;

import lombok.Data;

/**
 * 定时任务列表分页查询参数。
 */
@Data
public class JobInfoQuery {
    private String keyword;
    private String jobGroup;
    private String serviceName;
    private Integer status;
    private long page = 1;
    private long size = 20;
}
