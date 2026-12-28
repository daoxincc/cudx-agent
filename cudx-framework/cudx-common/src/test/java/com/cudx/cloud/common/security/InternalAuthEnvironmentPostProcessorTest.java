package com.cudx.cloud.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link InternalAuthEnvironmentPostProcessor} 与 {@link InternalAuthProperties} 真实绑定契约测试。
 */
class InternalAuthEnvironmentPostProcessorTest {

    private final InternalAuthEnvironmentPostProcessor processor = new InternalAuthEnvironmentPostProcessor();

    @Test
    @DisplayName("仅配置短环境变量 CUDX_INTERNAL_AUTH_SECRET 时，必须自动绑定到 InternalAuthProperties 且通过生产基线校验")
    void shortEnvAlias_bindsInternalAuthSecretAndPassesProdBaseline() {
        StandardEnvironment env = cleanEnvironment(Map.of(
                "spring.application.name", "cudx-system-service",
                "CUDX_INTERNAL_AUTH_SECRET", "prod-strong-internal-secret-9876543210",
                "CUDX_JWT_SECRET", "prod-strong-jwt-secret-9876543210"
        ));
        env.setActiveProfiles("prod");

        processor.postProcessEnvironment(env, null);

        InternalAuthProperties props = Binder.get(env)
                .bindOrCreate("cudx.security.internal-auth", InternalAuthProperties.class);
        assertEquals("prod-strong-internal-secret-9876543210", props.getSecret());
        assertDoesNotThrow(() -> SecurityBaselineValidator.validateOrThrow(env));
    }

    @Test
    @DisplayName("显式配置 cudx.security.internal-auth.secret 时，优先级高于环境变量别名")
    void explicitProperty_takesPrecedenceOverEnvAlias() {
        StandardEnvironment env = cleanEnvironment(Map.of(
                "cudx.security.internal-auth.secret", "explicit-secret-value-1234567890",
                "CUDX_INTERNAL_AUTH_SECRET", "alias-secret-value-1234567890"
        ));

        processor.postProcessEnvironment(env, null);

        InternalAuthProperties props = Binder.get(env)
                .bindOrCreate("cudx.security.internal-auth", InternalAuthProperties.class);
        assertEquals("explicit-secret-value-1234567890", props.getSecret());
    }

    @Test
    @DisplayName("prod 环境下未配置密钥时，即使经过后置处理器仍必须 fail-fast 阻断启动")
    void missingSecretInProd_stillFailsFast() {
        StandardEnvironment env = cleanEnvironment(Map.of(
                "spring.application.name", "cudx-gateway"
        ));
        env.setActiveProfiles("prod");

        processor.postProcessEnvironment(env, null);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> SecurityBaselineValidator.validateOrThrow(env));
        assertTrue(ex.getMessage().contains("CUDX_INTERNAL_AUTH_SECRET"));
    }

    private StandardEnvironment cleanEnvironment(Map<String, Object> props) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addFirst(new MapPropertySource("test-props", props));
        return env;
    }
}
