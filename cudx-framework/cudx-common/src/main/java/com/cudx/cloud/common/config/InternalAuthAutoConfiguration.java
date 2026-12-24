package com.cudx.cloud.common.config;

import com.cudx.cloud.common.security.InternalAuthProperties;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.SecurityBaselineValidator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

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
        boolean strictEnv = SecurityBaselineValidator.isStrictEnvironment(environment);
        boolean usingDefault = SecurityBaselineValidator.isMissingOrDefaultSecret(properties.getSecret());
        if (strictEnv && properties.isEnabled() && usingDefault) {
            if (properties.isFailFastOnDefaultSecret()) {
                throw new IllegalStateException(
                        "SIT/生产环境严禁缺失或使用默认内部签名密钥，请配置环境变量 CUDX_INTERNAL_AUTH_SECRET");
            }
            log.error("安全告警：SIT/生产环境仍在使用默认的 CUDX_INTERNAL_AUTH_SECRET，请尽快通过环境变量覆盖！");
        }
        return new InternalAuthSigner(properties);
    }
}
