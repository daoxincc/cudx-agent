package com.cudx.cloud.api.job.dto;

import com.cudx.cloud.api.job.enums.JobHandleStatus;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 执行器回报给调度中心的任务执行结果回调请求。
 *
 * @param logId           执行日志主键
 * @param handleStatus    执行状态（RUNNING / SUCCESS / FAILED / TIMEOUT / KILLED）
 * @param handleMsg       执行摘要、采集日志或异常堆栈
 * @param handleStartTime 实际开始执行时间
 * @param handleEndTime   实际结束执行时间
 * @param durationMs      执行耗时（毫秒）
 */
public record JobCallbackRequest(
        UUID logId,
        JobHandleStatus handleStatus,
        String handleMsg,
        OffsetDateTime handleStartTime,
        OffsetDateTime handleEndTime,
        Long durationMs
) {
}
