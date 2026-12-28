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
 * OAuth2 注册客户端元数据实体（对应 {@code auth_center.oauth2_registered_client}）。
 */
@Data
@TableName("auth_center.oauth2_registered_client")
public class OAuth2RegisteredClientEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    @TableField("client_id")
    private String clientId;

    @TableField("client_id_issued_at")
    private OffsetDateTime clientIdIssuedAt;

    @TableField("client_secret")
    private String clientSecret;

    @TableField("client_secret_expires_at")
    private OffsetDateTime clientSecretExpiresAt;

    @TableField("client_name")
    private String clientName;

    @TableField("client_authentication_methods")
    private String clientAuthenticationMethods;

    @TableField("authorization_grant_types")
    private String authorizationGrantTypes;

    @TableField("redirect_uris")
    private String redirectUris;

    @TableField("post_logout_redirect_uris")
    private String postLogoutRedirectUris;

    private String scopes;

    @TableField("access_token_ttl_seconds")
    private Integer accessTokenTtlSeconds;

    @TableField("refresh_token_ttl_seconds")
    private Integer refreshTokenTtlSeconds;

    @TableField("require_proof_key")
    private Boolean requireProofKey;

    @TableField("require_authorization_consent")
    private Boolean requireAuthorizationConsent;

    private Boolean enabled;

    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(value = "updated_at", fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
