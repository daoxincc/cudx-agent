package com.cudx.cloud.audit.entity;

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
 * 审计告警规则与热数据保留策略实体，对应表 {@code audit_center.audit_policy_config}。
 */
@Data
@TableName("audit_center.audit_policy_config")
public class AuditPolicyConfigEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID（租户级唯一） */
    private String tenantId;
    /** 单会话 Token 异常飙升告警阈值 */
    private Long sessionTokenSpikeThreshold;
    /** 工具连续失败告警统计窗口（分钟） */
    private Integer toolFailureWindowMinutes;
    /** 工具连续失败告警触发阈值（次） */
    private Long toolFailureThreshold;
    /** 安全护栏拦截告警统计窗口（分钟） */
    private Integer guardrailWindowMinutes;
    /** 安全护栏拦截告警触发阈值（次） */
    private Long guardrailThreshold;
    /** 登录暴力破解告警统计窗口（分钟） */
    private Integer loginFailureWindowMinutes;
    /** 登录暴力破解告警触发阈值（次） */
    private Long loginFailureThreshold;
    /** 审计热数据保留天数 */
    private Integer hotRetentionDays;
    /** 最近更新操作人 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;
    /** 最近更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
