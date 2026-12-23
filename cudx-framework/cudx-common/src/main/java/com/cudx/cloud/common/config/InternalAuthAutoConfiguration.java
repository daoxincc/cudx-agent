package com.cudx.cloud.common.config;

import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.InternalAuthProperties;
import com.cudx.cloud.common.security.InternalAuthSigner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import java.util.Arrays;

/**
 * 内部服务间零信任签名自动装配（同时适用于 WebFlux 网关与 Servlet 微服务）。
 */
@Slf4j
@AutoConfiguration
@EnableConfigurationProperties(InternalAuthProperties.class)
public class InternalAuthAutoConfiguration {

    /**
     * 注册内部服务间 HMAC-SHA256 身份头签名器。
     *
     * @param properties  内部签名配置属性
     * @param environment Spring 运行环境（用于检测 prod 环境默认密钥风险）
     * @return 内部签名器实例
     */
    @Bean
    @ConditionalOnMissingBean
    public InternalAuthSigner internalAuthSigner(InternalAuthProperties properties, Environment environment) {
        boolean isProd = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> "prod".equalsIgnoreCase(p));
        boolean usingDefault = properties.getSecret() == null
                || properties.getSecret().isBlank()
                || AuthHeaderConstants.DEFAULT_INTERNAL_AUTH_SECRET.equals(properties.getSecret().trim());
        if (isProd && properties.isEnabled() && usingDefault) {
            if (properties.isFailFastOnDefaultSecret()) {
                throw new IllegalStateException(
                        "生产环境严禁使用默认内部签名密钥，请配置环境变量 CUDX_INTERNAL_AUTH_SECRET");
            }
            log.error("安全告警：生产环境仍在使用默认的 CUDX_INTERNAL_AUTH_SECRET，请尽快通过环境变量覆盖！");
        }
        return new InternalAuthSigner(properties);
    }
}
