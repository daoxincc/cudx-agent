package com.cudx.cloud.common.security;

/**
 * 网关鉴权通过后向内部微服务透传的统一身份与权限请求头常量。
 */
public final class AuthHeaderConstants {

    private AuthHeaderConstants() {}

    public static final String AUTHORIZATION = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";

    public static final String HEADER_USER_ID = "X-User-Id";
    public static final String HEADER_USER_NAME = "X-User-Name";
    public static final String HEADER_USER_ROLES = "X-User-Roles";
    public static final String HEADER_USER_PERMISSIONS = "X-User-Permissions";
    public static final String HEADER_USER_ADMIN = "X-User-Admin";
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";

    public static final String DEFAULT_JWT_SECRET = "cudx-agent-platform-jwt-secret-key-2026-please-override-in-prod";
}
