package com.cudx.cloud.job.dto;

import lombok.Data;

import java.util.UUID;

/**
 * 任务执行日志分页查询参数。
 */
@Data
public class JobLogQuery {
    private UUID jobId;
    private String jobCode;
    private String triggerType;
    private String handleStatus;
    private long page = 1;
    private long size = 20;
}
