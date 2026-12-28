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
 * AI Token 逐笔消耗明细流水实体，对应 {@code platform_admin.ai_token_usage_log}。
 */
@Data
@TableName("platform_admin.ai_token_usage_log")
public class AiTokenUsageLogEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private String usageScene;
    private UUID costOrgId;
    private String costOrgName;
    private String userId;
    private String username;
    private String bizType;
    private String bizId;
    private String bizName;
    private String runId;
    private String traceId;
    private UUID modelDefinitionId;
    private String modelName;
    private String providerType;
    private Long promptTokens;
    private Long completionTokens;
    private Long cachedTokens;
    private Long totalTokens;
    private BigDecimal estimatedCost;
    private Long latencyMs;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
