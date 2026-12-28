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

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;

    private UUID orgId;

    private String systemCode;

    private String systemName;

    private String baseUrl;

    private String defaultProtocol;

    private String authType;

    /** AES-GCM 加密后的鉴权配置 JSON 密文 */
    private String authConfigEnc;

    private Integer timeoutMs;

    private String description;

    private String status;

    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
