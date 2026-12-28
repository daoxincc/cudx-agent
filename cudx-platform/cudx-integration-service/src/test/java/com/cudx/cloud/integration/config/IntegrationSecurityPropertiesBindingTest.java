package com.cudx.cloud.integration.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link IntegrationSecurityProperties} 真实 {@code application.yml} 配置绑定测试。
 */
class IntegrationSecurityPropertiesBindingTest {

    @Test
    @DisplayName("真实 YAML 绑定：默认安全参数与显式覆盖 strict-external-only/限流/熔断均准确生效")
    void yamlBinding_defaultsAndStrictOverrides() throws IOException {
        IntegrationSecurityProperties defaults = bindFromApplicationYaml(Map.of());
        assertFalse(defaults.isStrictExternalOnly());
        assertTrue(defaults.getMaxCallsPerMinutePerSystem() > 0);
        assertTrue(defaults.getCircuitFailureThreshold() > 0);

        IntegrationSecurityProperties strict = bindFromApplicationYaml(Map.of(
                "cudx.integration.security.strict-external-only", "true",
                "cudx.integration.security.max-calls-per-minute-per-system", "60",
                "cudx.integration.security.circuit-failure-threshold", "3"
        ));
        assertTrue(strict.isStrictExternalOnly());
        assertEquals(60, strict.getMaxCallsPerMinutePerSystem());
        assertEquals(3, strict.getCircuitFailureThreshold());
    }

    private IntegrationSecurityProperties bindFromApplicationYaml(Map<String, Object> overrides) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);

        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        for (PropertySource<?> source : loader.load("application.yml", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(source);
        }
        if (!overrides.isEmpty()) {
            env.getPropertySources().addFirst(new MapPropertySource("test-overrides", overrides));
        }
        return Binder.get(env).bindOrCreate("cudx.integration.security", IntegrationSecurityProperties.class);
    }
}
