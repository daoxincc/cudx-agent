package com.cudx.cloud.api.job.dto;

import com.cudx.cloud.api.job.enums.JobBlockStrategy;

import java.util.UUID;

/**
 * 调度中心下发给执行器的任务触发请求。
 *
 * @param jobId          任务主键
 * @param logId          执行日志主键
 * @param jobCode        任务编码
 * @param handlerName    处理器名称
 * @param param          执行参数（JSON 字符串）
 * @param shardIndex     当前分片索引
 * @param shardTotal     分片总数
 * @param timeoutSeconds 执行超时秒数（<=0 表示不限时）
 * @param blockStrategy  阻塞策略（DISCARD_LATER / SERIAL / COVER_EARLY）
 * @param tenantId       调度端从任务定义读取的所属租户
 * @param traceId        链路追踪 ID
 */
public record JobExecuteRequest(
        UUID jobId,
        UUID logId,
        String jobCode,
        String handlerName,
        String param,
        int shardIndex,
        int shardTotal,
        int timeoutSeconds,
        JobBlockStrategy blockStrategy,
        String tenantId,
        String traceId
) {
}
