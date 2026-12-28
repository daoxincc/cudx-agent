package com.cudx.cloud.job.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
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

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private UUID jobId;
    private String jobCode;
    private String jobName;
    private String triggerType;
    private UUID triggerUserId;
    private String traceId;
    private String executorAddress;
    private String handlerName;
    private String jobParam;
    private Integer shardIndex;
    private Integer shardTotal;
    private Integer retryAttempt;
    private OffsetDateTime triggerTime;
    private String triggerStatus;
    private String triggerMsg;
    private OffsetDateTime handleStartTime;
    private OffsetDateTime handleEndTime;
    private Long durationMs;
    private String handleStatus;
    private String handleMsg;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
