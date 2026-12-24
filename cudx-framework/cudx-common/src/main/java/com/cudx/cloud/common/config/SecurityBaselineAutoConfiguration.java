package com.cudx.cloud.common.config;

import com.cudx.cloud.common.security.SecurityBaselineValidator;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * 平台安全基线启动强校验自动装配。
 * <p>
 * 在 SIT 与生产环境下自动执行 {@link SecurityBaselineValidator#validateOrThrow(Environment)}，
 * 缺少关键密钥或仍使用默认开发凭证时直接阻断容器启动。
 */
@AutoConfiguration
public class SecurityBaselineAutoConfiguration {

    /**
     * 注册安全基线启动校验器 Bean。
     *
     * @param environment Spring 运行环境
     * @return 初始化校验回调
     */
    @Bean
    public InitializingBean securityBaselineInitializer(Environment environment) {
        return () -> SecurityBaselineValidator.validateOrThrow(environment);
    }
}
