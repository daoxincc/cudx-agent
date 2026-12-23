package com.cudx.cloud.common.security;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 内部微服务间零信任身份头签名配置。
 */
@Data
@ConfigurationProperties(prefix = "cudx.security.internal-auth")
public class InternalAuthProperties {

    /** 是否启用服务间身份头 HMAC 签名与验签（默认开启）。 */
    private boolean enabled = true;

    /** 共享 HMAC 签名密钥，生产环境须通过环境变量 {@code CUDX_INTERNAL_AUTH_SECRET} 覆盖。 */
    private String secret = AuthHeaderConstants.DEFAULT_INTERNAL_AUTH_SECRET;

    /** 允许的最大时钟偏移与重放窗口（单位：秒，默认 300 秒）。 */
    private long maxClockSkewSeconds = 300L;

    /** 生产环境检测到默认密钥时是否拒绝启动（默认 false 仅打印严重告警，开启后 fail-fast）。 */
    private boolean failFastOnDefaultSecret = false;
}
