package com.cudx.cloud.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 定时任务定义实体，对应表 {@code job_center.job_info}。
 */
@Data
@TableName("job_center.job_info")
public class JobInfoEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private UUID orgId;
    private UUID ownerUserId;
    private String jobCode;
    private String jobName;
    private String jobGroup;
    private String executorType;
    private String serviceName;
    private String handlerName;
    private String jobParam;
    private String scheduleType;
    private String scheduleConf;
    private String routeStrategy;
    private String blockStrategy;
    private String misfireStrategy;
    private Integer timeoutSeconds;
    private Integer retryCount;
    private String alarmUserIds;
    /** 0=暂停 / 1=运行中 */
    private Integer status;
    private OffsetDateTime lastTriggerTime;
    private OffsetDateTime nextTriggerTime;
    private String remark;
    private String createdBy;
    private OffsetDateTime createdAt;
    private String updatedBy;
    private OffsetDateTime updatedAt;

    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
