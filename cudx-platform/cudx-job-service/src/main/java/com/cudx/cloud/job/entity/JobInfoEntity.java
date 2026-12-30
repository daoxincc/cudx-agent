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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 所属组织 ID */
    private UUID orgId;

    /** 任务负责人用户 ID */
    private UUID ownerUserId;

    /** 任务唯一编码 */
    private String jobCode;

    /** 任务名称 */
    private String jobName;

    /** 任务分组（如 platform / ai / biz） */
    private String jobGroup;

    /** 执行器类型（BEAN / HTTP） */
    private String executorType;

    /** 目标微服务名称（BEAN 模式下用于服务发现） */
    private String serviceName;

    /** 任务处理器名称（@CudxJob 名称或 HTTP 回调地址） */
    private String handlerName;

    /** 任务执行参数（JSON 字符串） */
    private String jobParam;

    /** 调度类型（CRON / FIX_RATE / ONCE） */
    private String scheduleType;

    /** 调度配置（Cron 表达式 / 固定间隔秒数 / 单次执行时间） */
    private String scheduleConf;

    /** 路由策略（ROUND_ROBIN / RANDOM / FIRST / FAILOVER / SHARDING_BROADCAST） */
    private String routeStrategy;

    /** 阻塞处理策略（DISCARD_LATER / SERIAL / COVER_EARLY） */
    private String blockStrategy;

    /** 调度过期补偿策略（IGNORE / FIRE_ONCE_NOW） */
    private String misfireStrategy;

    /** 任务执行超时时间（秒） */
    private Integer timeoutSeconds;

    /** 失败最大重试次数 */
    private Integer retryCount;

    /** 失败或超时告警接收人用户 ID 列表（逗号分隔） */
    private String alarmUserIds;

    /** 0=暂停 / 1=运行中 */
    private Integer status;

    /** 调度配置/暂停版本号（暂停或修改配置时递增，用于拦截跨实例旧预读计划） */
    private Integer scheduleVersion;

    /** 上次触发调度时间 */
    private OffsetDateTime lastTriggerTime;

    /** 下次计划触发调度时间 */
    private OffsetDateTime nextTriggerTime;

    /** 任务备注说明 */
    private String remark;

    /** 创建人 */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最近更新人 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;

    /** 最近更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    /** 逻辑删除标记 */
    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
