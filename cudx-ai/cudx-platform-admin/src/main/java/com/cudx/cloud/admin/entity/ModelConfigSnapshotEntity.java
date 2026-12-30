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

    /** 快照主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 关联模型定义 ID */
    private UUID modelDefinitionId;
    /** 模型配置修订号 */
    private Integer configRevision;
    /** 所属模型供应商 ID */
    private UUID providerId;
    /** 供应商协议类型（OPENAI_COMPATIBLE / OLLAMA / TEI） */
    private String providerType;
    /** 供应商服务基础地址 */
    private String baseUrl;
    /** 加密后的访问密钥 */
    private String apiKeyEnc;
    /** 实际调用模型标识 */
    private String modelName;
    /** 模型用途类型（CHAT / EMBEDDING / RERANK） */
    private String modelType;
    /** 是否支持工具调用 */
    private Boolean supportsToolCalling;
    /** 是否支持深度思考 */
    private Boolean supportsThinking;
    /** 上下文窗口大小 */
    private Integer contextWindow;
    /** 最大输出 Token 上限 */
    private Integer maxOutputTokens;
    /** 请求超时时间（毫秒） */
    private Integer timeoutMs;
    /** 失败最大重试次数 */
    private Integer maxRetries;
    /** 配置内容指纹摘要 */
    private String configDigest;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
