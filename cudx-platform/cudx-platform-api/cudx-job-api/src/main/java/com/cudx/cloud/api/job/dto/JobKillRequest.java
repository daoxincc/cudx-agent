package com.cudx.cloud.api.job.dto;

import java.util.UUID;

/**
 * 调度中心下发给执行器的任务终止请求。
 *
 * @param jobId 任务主键
 * @param logId 本次执行日志主键
 */
public record JobKillRequest(UUID jobId, UUID logId) {
}
