package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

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
    /** 是否默认模型 */
    @TableField("is_default")
    private Boolean defaultModel;
    /** 是否启用 */
    private Boolean enabled;
    /** 创建时间 */
    private OffsetDateTime createdAt;
    /** 更新时间 */
    private OffsetDateTime updatedAt;
}
