package com.cudx.cloud.integration.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 外部系统连接器实体（维护公共基址、默认协议与加密鉴权凭证）。
 */
@Data
@TableName("integration_center.int_system")
public class IntSystemEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 所属组织 ID */
    private UUID orgId;

    /** 外部系统唯一编码 */
    private String systemCode;

    /** 外部系统显示名称 */
    private String systemName;

    /** 外部系统基础访问地址（Base URL） */
    private String baseUrl;

    /** 默认通信协议（REST / SOAP_1_1 / SOAP_1_2） */
    private String defaultProtocol;

    /** 鉴权认证方式（如 NONE / BASIC / BEARER / API_KEY / OAUTH2 等） */
    private String authType;

    /** AES-GCM 加密后的鉴权配置 JSON 密文 */
    private String authConfigEnc;

    /** 系统级默认请求超时时间（毫秒） */
    private Integer timeoutMs;

    /** 外部系统描述说明 */
    private String description;

    /** 系统启停状态（ENABLED / DISABLED） */
    private String status;

    /** 创建人 */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最近更新人 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;

    /** 最近更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    /** 逻辑删除标记 */
    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
