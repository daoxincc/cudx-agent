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
 * AI Token 周期用量汇总账本实体，对应 {@code platform_admin.ai_token_usage_ledger}。
 */
@Data
@TableName("platform_admin.ai_token_usage_ledger")
public class AiTokenUsageLedgerEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private String usageScene;
    private String ownerType;
    private String ownerId;
    private String ownerName;
    private String periodType;
    private String periodKey;
    private Long promptTokens;
    private Long completionTokens;
    private Long cachedTokens;
    private Long totalTokens;
    private BigDecimal estimatedCost;
    private Integer requestCount;
    private Boolean warned;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
