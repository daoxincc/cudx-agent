package com.cudx.cloud.job.dto;

import lombok.Data;

/**
 * 手动触发定时任务请求体。
 */
@Data
public class JobTriggerRequest {
    /** 可选：临时覆盖本次执行的参数（为空则使用任务默认参数） */
    private String param;
}
