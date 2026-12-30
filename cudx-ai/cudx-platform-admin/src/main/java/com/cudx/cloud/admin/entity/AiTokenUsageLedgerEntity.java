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

    /** 账本记录主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;
    /** 使用场景（对话 / 工作流等） */
    private String usageScene;
    /** 归属主体类型（用户 / 组织 / 租户等） */
    private String ownerType;
    /** 归属主体标识 */
    private String ownerId;
    /** 归属主体名称 */
    private String ownerName;
    /** 统计周期类型（DAY / MONTH） */
    private String periodType;
    /** 统计周期键（如 2026-01-01 或 2026-01） */
    private String periodKey;
    /** 累计输入 Token 数 */
    private Long promptTokens;
    /** 累计输出 Token 数 */
    private Long completionTokens;
    /** 累计命中缓存 Token 数 */
    private Long cachedTokens;
    /** 累计总 Token 数 */
    private Long totalTokens;
    /** 累计预估费用 */
    private BigDecimal estimatedCost;
    /** 累计请求次数 */
    private Integer requestCount;
    /** 是否已触发超额预警 */
    private Boolean warned;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
