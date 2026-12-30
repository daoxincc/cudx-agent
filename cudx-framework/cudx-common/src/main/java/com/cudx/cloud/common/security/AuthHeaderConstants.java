package com.cudx.cloud.common.security;

/**
 * 网关鉴权通过后向内部微服务透传的统一身份、激活组织与权限请求头常量。
 */
public final class AuthHeaderConstants {

    /** 私有构造器，禁止外部实例化 */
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

    /** 大组织集合外置引用 ID（当允许访问组织数超过内联阈值时透传该短摘要，防 HTTP 431 溢出）。 */
    public static final String HEADER_ALLOWED_ORG_REF = "X-Allowed-Org-Ref";

    /** JWT 与 HTTP Header 允许直接内联的最大组织 UUID 数量（32 个约 1.2KB，超过即自动切换为外置引用）。 */
    public static final int MAX_INLINE_ALLOWED_ORG_IDS = 32;

    /** 内部服务间可信身份签名时间戳（Unix Epoch 秒）。 */
    public static final String HEADER_INTERNAL_TS = "X-Internal-Ts";

    /** 内部服务间可信身份 HMAC-SHA256 签名（Base64URL）。 */
    public static final String HEADER_INTERNAL_SIG = "X-Internal-Sig";

    /** 分布式链路追踪 ID 请求头。 */
    public static final String HEADER_TRACE_ID = "X-Trace-Id";

    /** 业务会话 ID 请求头。 */
    public static final String HEADER_SESSION_ID = "X-Session-Id";

    /** 客户端真实 IP 请求头。 */
    public static final String HEADER_REAL_IP = "X-Real-IP";

    public static final String DEFAULT_JWT_SECRET = "cudx-agent-platform-jwt-secret-key-2026-please-override-in-prod";

    /** 内部服务间签名默认密钥（生产环境必须通过 CUDX_INTERNAL_AUTH_SECRET 环境变量覆盖）。 */
    public static final String DEFAULT_INTERNAL_AUTH_SECRET =
            "cudx-internal-hmac-secret-2026-please-override-in-prod";
}
