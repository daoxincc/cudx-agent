package com.cudx.cloud.auth.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * OAuth2 用户授权同意记录实体（对应 {@code auth_center.oauth2_authorization_consent}）。
 */
@Data
@TableName("auth_center.oauth2_authorization_consent")
public class OAuth2AuthorizationConsentEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 已注册客户端标识 */
    @TableField("registered_client_id")
    private String registeredClientId;

    /** 授权主体用户名 */
    @TableField("principal_name")
    private String principalName;

    /** 用户已同意授予的权限集合（逗号分隔） */
    private String authorities;

    /** 创建时间 */
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
