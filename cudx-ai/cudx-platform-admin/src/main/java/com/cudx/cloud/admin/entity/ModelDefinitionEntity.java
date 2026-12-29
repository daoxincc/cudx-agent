package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 模型定义实体类，对应表 {@code platform_admin.model_definition}。
 */
@Data
@TableName("platform_admin.model_definition")
public class ModelDefinitionEntity {

    /** 模型定义主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 所属供应商 ID */
    private UUID providerId;
    /** 实际调用模型标识（如 gpt-4o / qwen2.5:14b） */
    private String modelName;
    /** 前端展示名称 */
    private String displayName;
    /** 用途类型（CHAT / EMBEDDING / RERANK） */
    private String modelType;
    /** 是否支持工具调用 */
    private Boolean supportsToolCalling;
    /** 是否支持深度思考 */
    private Boolean supportsThinking;
    /** 上下文窗口大小 */
    private Integer contextWindow;
    /** 最大输出 Token 上限（为空表示跟随调用场景默认值） */
    private Integer maxOutputTokens;
    /** 输入单价（每千 Token） */
    @TableField("input_price_per_1k")
    private BigDecimal inputPricePer1k;
    /** 输出单价（每千 Token） */
    @TableField("output_price_per_1k")
    private BigDecimal outputPricePer1k;
    /** 命中缓存单价（每千 Token） */
    @TableField("cached_price_per_1k")
    private BigDecimal cachedPricePer1k;
    /** 计费币种（默认 CNY） */
    private String currency;
    /** 每分钟请求数上限（0 表示不限） */
    private Integer rateLimitRpm;
    /** 每分钟 Token 数上限（0 表示不限） */
    private Integer rateLimitTpm;
    /** 是否默认模型 */
    @TableField("is_default")
    private Boolean defaultModel;
    /** 是否启用 */
    private Boolean enabled;
    /** 配置修订号（每次原地编辑递增，用于不可变模型快照与评测门禁防陈旧） */
    private Integer configRevision;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
