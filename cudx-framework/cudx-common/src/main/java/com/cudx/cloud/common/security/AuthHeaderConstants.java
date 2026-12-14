package com.cudx.cloud.common.security;

/**
 * 网关鉴权通过后向内部微服务透传的统一身份、激活组织与权限请求头常量。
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

    /** 当前激活组织 ID（UUID 字符串）。 */
    public static final String HEADER_ORG_ID = "X-Org-Id";

    /** 当前激活组织编码。 */
    public static final String HEADER_ORG_CODE = "X-Org-Code";

    /** 当前激活组织下生效的数据权限范围（{@link DataScopeType} 名称）。 */
    public static final String HEADER_DATA_SCOPE = "X-Data-Scope";

    /** 当前激活组织下允许访问的组织 UUID 列表（逗号分隔，供下游数据权限零网络延迟过滤）。 */
    public static final String HEADER_ALLOWED_ORG_IDS = "X-Allowed-Org-Ids";

    public static final String DEFAULT_JWT_SECRET = "cudx-agent-platform-jwt-secret-key-2026-please-override-in-prod";
}
