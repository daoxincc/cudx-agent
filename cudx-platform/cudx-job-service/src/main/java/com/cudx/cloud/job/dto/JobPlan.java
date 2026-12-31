package com.cudx.cloud.job.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 到期前持久化的任务计划。
 *
 * @param id 计划编号
 * @param tenantId 租户编号
 * @param jobId 任务编号
 * @param scheduleVersion 预读时版本
 * @param executorType 执行模式
 * @param dueTime 计划时间
 * @param sourceLogId 重试来源日志编号
 */
public record JobPlan(UUID id, String tenantId, UUID jobId, int scheduleVersion,
                      String executorType, OffsetDateTime dueTime, UUID sourceLogId) {
}
