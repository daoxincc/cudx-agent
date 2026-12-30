package com.cudx.cloud.common.security;

/**
 * OAuth2 令牌会话与 Redis 存储键常量。
 * <p>
 * 供 {@code cudx-auth-service}（令牌签发与撤销）与 {@code cudx-gateway}（实时会话校验）共享。
 */
public final class OAuth2SessionConstants {

    /** 活跃访问令牌会话 Redis 键前缀（完整键：{@code cudx:auth:session:<jti>}）。 */
    public static final String REDIS_SESSION_PREFIX = "cudx:auth:session:";

    /** 用户活跃会话集合 Redis 键前缀（完整键：{@code cudx:auth:user_sessions:<userId>}）。 */
    public static final String REDIS_USER_SESSIONS_PREFIX = "cudx:auth:user_sessions:";

    /** OAuth2 RSA 签名密钥对 Redis 键（多实例与重启共享同一密钥对，避免 JWKS 失效）。 */
    public static final String REDIS_RSA_JWK_KEY = "cudx:oauth2:jwk:rsa-primary";

    /** 自定义 OAuth2 密码模式授权类型标识。 */
    public static final String GRANT_TYPE_PASSWORD = "urn:ietf:params:oauth:grant-type:password";

    /** 私有构造器，禁止外部实例化 */
    private OAuth2SessionConstants() {
    }
}
