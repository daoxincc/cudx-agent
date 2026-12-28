package com.cudx.cloud.common.security;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 安全密钥环境变量别名映射处理器：
 * 将 {@link SecurityBaselineValidator} 约定的短环境变量别名（如 {@code CUDX_INTERNAL_AUTH_SECRET}）
 * 自动映射至对应标准配置键（如 {@code cudx.security.internal-auth.secret}），
 * 避免各微服务 {@code application.yml} 漏声明占位符导致 Spring Boot 松散绑定断层。
 * <p>
 * 仅在目标标准配置键未显式配置时以低优先级回退写入，不覆盖显式配置与配置中心值。
 */
public class InternalAuthEnvironmentPostProcessor implements EnvironmentPostProcessor {

    private static final String PROPERTY_SOURCE_NAME = "cudxSecurityEnvAliases";

    private static final Map<String, String> ENV_TO_PROPERTY_ALIASES = Map.of(
            "CUDX_INTERNAL_AUTH_SECRET", "cudx.security.internal-auth.secret",
            "CUDX_JWT_SECRET", "cudx.auth.jwt-secret",
            "CUDX_SECRET_MASTER_KEY", "cudx.security.secret-master-key"
    );

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> mapped = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : ENV_TO_PROPERTY_ALIASES.entrySet()) {
            String envAlias = entry.getKey();
            String targetKey = entry.getValue();
            String explicit = environment.getProperty(targetKey);
            if (explicit != null && !explicit.isBlank()) {
                continue;
            }
            String aliasVal = environment.getProperty(envAlias);
            if (aliasVal != null && !aliasVal.isBlank()) {
                mapped.put(targetKey, aliasVal);
            }
        }
        if (!mapped.isEmpty()) {
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, mapped));
        }
    }
}
