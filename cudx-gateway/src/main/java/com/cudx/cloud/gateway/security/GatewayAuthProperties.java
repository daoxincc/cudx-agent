package com.cudx.cloud.gateway.security;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 网关鉴权路由配置属性：统一在配置文件（或 Nacos 配置中心）中维护免登录白名单与禁止外部直访的内部路径。
 */
@Data
@ConfigurationProperties(prefix = "cudx.auth")
public class GatewayAuthProperties {

    /** 兼容历史 HS256 令牌的签名密钥。 */
    private String jwtSecret;

    /** 免登录白名单路径列表（支持 Spring Ant 路径通配符，如 {@code /oauth2/**}）。 */
    private List<String> whitelist = new ArrayList<>();

    /** 禁止从外部网关直接访问的内部微服务接口路径列表（支持 Spring Ant 路径通配符）。 */
    private List<String> blockedInternalPaths = new ArrayList<>();
}
