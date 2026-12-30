package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 不可变模型与供应商配置快照实体，对应 {@code platform_admin.model_config_snapshot}（Wave 1 G3）。
 */
@Data
@TableName("platform_admin.model_config_snapshot")
public class ModelConfigSnapshotEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID modelDefinitionId;
    private Integer configRevision;
    private UUID providerId;
    private String providerType;
    private String baseUrl;
    private String apiKeyEnc;
    private String modelName;
    private String modelType;
    private Boolean supportsToolCalling;
    private Boolean supportsThinking;
    private Integer contextWindow;
    private Integer maxOutputTokens;
    private Integer timeoutMs;
    private Integer maxRetries;
    private String configDigest;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
