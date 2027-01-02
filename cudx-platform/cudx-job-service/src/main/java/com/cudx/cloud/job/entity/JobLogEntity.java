package com.cudx.cloud.job.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 定时任务执行日志实体，对应表 {@code job_center.job_log}。
 */
@Data
@TableName("job_center.job_log")
public class JobLogEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 关联定时任务 ID */
    private UUID jobId;

    /** 定时任务编码快照 */
    private String jobCode;

    /** 定时任务名称快照 */
    private String jobName;

    /** 触发方式（CRON / MANUAL / RETRY / API） */
    private String triggerType;

    /** 手动触发人用户 ID */
    private UUID triggerUserId;

    /** 分布式链路追踪 ID */
    private String traceId;

    /** 实际调度命中的执行器地址 */
    private String executorAddress;

    /** 任务处理器名称快照 */
    private String handlerName;

    /** 本次执行的任务参数快照 */
    private String jobParam;

    /** 分片索引（从 0 开始） */
    private Integer shardIndex;

    /** 分片总数 */
    private Integer shardTotal;

    /** 当前重试次数序号（0 表示首次执行） */
    private Integer retryAttempt;

    /** 派发时的调度版本，历史日志为空时禁止跨版本自动重试。 */
    private Integer scheduleVersion;

    /** 派发时的超时配置快照，单位为秒。 */
    private Integer timeoutSeconds;

    /** 调度触发时间 */
    private OffsetDateTime triggerTime;

    /** 调度触发状态（PENDING / SUCCESS / FAILED） */
    private String triggerStatus;

    /** 调度触发结果说明 */
    private String triggerMsg;

    /** 执行器开始处理时间 */
    private OffsetDateTime handleStartTime;

    /** 执行器结束处理时间 */
    private OffsetDateTime handleEndTime;

    /** 任务执行耗时（毫秒） */
    private Long durationMs;

    /** 执行结果状态（WAITING / RUNNING / SUCCESS / FAILED / TIMEOUT / KILLED） */
    private String handleStatus;

    /** 执行结果详情或异常日志 */
    private String handleMsg;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /**
     * 判断任务定义是否属于本条执行记录，防止误关联触发跨租户重试或通知。
     *
     * @param job 当前任务定义
     * @return 任务标识与租户均有效且一致时返回真
     */
    public boolean belongsTo(JobInfoEntity job) {
        return job != null && jobId != null && jobId.equals(job.getId())
                && tenantId != null && !tenantId.isBlank() && tenantId.equals(job.getTenantId());
    }
}
