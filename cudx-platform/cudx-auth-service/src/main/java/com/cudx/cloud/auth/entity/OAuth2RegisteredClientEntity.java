package com.cudx.cloud.auth.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 客户端唯一标识 */
    @TableField("client_id")
    private String clientId;

    /** 客户端标识签发时间 */
    @TableField("client_id_issued_at")
    private OffsetDateTime clientIdIssuedAt;

    /** 客户端密钥（加密存储） */
    @TableField("client_secret")
    private String clientSecret;

    /** 客户端密钥过期时间 */
    @TableField("client_secret_expires_at")
    private OffsetDateTime clientSecretExpiresAt;

    /** 客户端显示名称 */
    @TableField("client_name")
    private String clientName;

    /** 支持的客户端认证方式（逗号分隔） */
    @TableField("client_authentication_methods")
    private String clientAuthenticationMethods;

    /** 支持的授权许可类型（逗号分隔） */
    @TableField("authorization_grant_types")
    private String authorizationGrantTypes;

    /** 允许的授权回调地址列表（逗号分隔） */
    @TableField("redirect_uris")
    private String redirectUris;

    /** 允许的登出后重定向地址列表（逗号分隔） */
    @TableField("post_logout_redirect_uris")
    private String postLogoutRedirectUris;

    /** 允许申请的权限范围集合（逗号分隔） */
    private String scopes;

    /** 访问令牌有效期（秒） */
    @TableField("access_token_ttl_seconds")
    private Integer accessTokenTtlSeconds;

    /** 刷新令牌有效期（秒） */
    @TableField("refresh_token_ttl_seconds")
    private Integer refreshTokenTtlSeconds;

    /** 登录人机验证模式（ALWAYS / ADAPTIVE / DISABLED） */
    @TableField("login_captcha_mode")
    private String loginCaptchaMode;

    /** 自适应人机验证连续失败触发阈值（次） */
    @TableField("login_captcha_fail_threshold")
    private Integer loginCaptchaFailThreshold;

    /** 是否强制要求 PKCE 校验 */
    @TableField("require_proof_key")
    private Boolean requireProofKey;

    /** 是否需要用户显式授权同意 */
    @TableField("require_authorization_consent")
    private Boolean requireAuthorizationConsent;

    /** 客户端是否启用 */
    private Boolean enabled;

    /** 创建时间 */
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最近更新时间 */
    @TableField(value = "updated_at", fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
