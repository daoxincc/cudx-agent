package com.cudx.cloud.job.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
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
    /** 调度配置/暂停版本号（暂停或修改配置时递增，用于拦截跨实例旧预读计划） */
    private Integer scheduleVersion;
    private OffsetDateTime lastTriggerTime;
    private OffsetDateTime nextTriggerTime;
    private String remark;
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
