package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * AI Token 配额规则实体，对应 {@code platform_admin.ai_token_quota_policy}。
 */
@Data
@TableName("platform_admin.ai_token_quota_policy")
public class AiTokenQuotaPolicyEntity {

    /** 配额规则主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;
    /** 作用域类型（租户默认 / 组织 / 角色 / 个人 / 工作流组织池） */
    private String scopeType;
    /** 目标对象标识（组织 ID / 角色编码 / 用户 ID 等） */
    private String targetId;
    /** 目标对象展示名称 */
    private String targetName;
    /** 日 Token 限额（-1 表示不限） */
    private Long dailyTokenLimit;
    /** 月 Token 限额（-1 表示不限） */
    private Long monthlyTokenLimit;
    /** 月费用限额（-1 表示不限） */
    private BigDecimal monthlyCostLimit;
    /** 超额动作（BLOCK / WARN） */
    private String exceedAction;
    /** 预警阈值百分比（默认 80） */
    private Integer warnThresholdPct;
    /** 规则状态（ACTIVE / DISABLED） */
    private String status;
    /** 备注说明 */
    private String remark;
    /** 创建人用户 ID */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
