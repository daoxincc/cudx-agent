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

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 模型供应商实体类，对应表 {@code platform_admin.model_provider}。
 */
@Data
@TableName("platform_admin.model_provider")
public class ModelProviderEntity {

    /** 供应商主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 供应商名称 */
    private String name;
    /** 协议类型（OPENAI_COMPATIBLE / OLLAMA / TEI） */
    private String providerType;
    /** 服务基础地址 */
    private String baseUrl;
    /** 可选自定义健康检查相对路径（如 /health、/healthz；为空时按协议默认探测） */
    private String healthCheckPath;
    /** 访问密钥（本地服务可为空，静态加密存储） */
    private String apiKey;
    /** 请求超时时间（毫秒） */
    private Integer timeoutMs;
    /** 失败最大重试次数 */
    private Integer maxRetries;
    /** 是否启用 */
    private Boolean enabled;
    /** 健康状态（UNKNOWN / UP / DOWN） */
    private String healthStatus;
    /** 最近健康检查时间 */
    private OffsetDateTime lastCheckedAt;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
