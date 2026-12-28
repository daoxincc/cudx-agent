package com.cudx.cloud.gateway.security;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 网关 OAuth2 JWT 验签与活跃会话 Redis 降级策略配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "cudx.oauth2")
public class OAuth2JwtProperties {

    /** OAuth2 JWKS 公钥端点地址。 */
    private String jwksUri = "http://cudx-auth-service/oauth2/jwks";

    /** 系统服务动态权限快照内部回源端点地址。 */
    private String systemScopeUri = "http://cudx-system-service/api/v1/system/internal/auth/scope-snapshot";

    /** 是否启用网关动态权限快照同步（开启后角色/数据权限/组织树/任职变更秒级生效）。 */
    private boolean dynamicScopeEnabled = true;

    /** 系统服务动态权限快照回源超时时间（毫秒），默认 2000ms。 */
    private long scopeRefreshTimeoutMs = 2000L;

    /** 活跃会话 Redis 校验超时时间（毫秒），默认 1500ms，防止 Redis 挂起拖垮网关。 */
    private long sessionRedisTimeoutMs = 1500L;

    /**
     * Redis 不可用或超时时的会话校验降级策略：
     * <ul>
     *   <li>{@code true}（默认，Fail-Open）：已通过 RS256 验签且未过期的令牌降级放行，保障业务高可用；</li>
     *   <li>{@code false}（Fail-Closed）：严格拒绝访问，防止已登出/被踢令牌在故障窗口期继续访问。</li>
     * </ul>
     */
    private boolean sessionRedisFailOpen = true;
}
