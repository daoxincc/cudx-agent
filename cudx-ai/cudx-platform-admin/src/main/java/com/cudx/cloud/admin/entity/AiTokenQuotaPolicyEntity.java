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

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private String scopeType;
    private String targetId;
    private String targetName;
    private Long dailyTokenLimit;
    private Long monthlyTokenLimit;
    private BigDecimal monthlyCostLimit;
    private String exceedAction;
    private Integer warnThresholdPct;
    private String status;
    private String remark;
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
