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
