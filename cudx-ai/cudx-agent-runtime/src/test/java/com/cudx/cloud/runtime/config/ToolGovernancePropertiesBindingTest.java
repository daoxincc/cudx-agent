package com.cudx.cloud.runtime.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ToolGovernanceProperties} 真实 {@code application.yml} 配置绑定测试。
 */
class ToolGovernancePropertiesBindingTest {

    @Test
    @DisplayName("真实 YAML 绑定：HITL 工具治理默认配置与显式覆盖 approval-methods 准确生效")
    void yamlBinding_defaultsAndApprovalMethodsOverride() throws IOException {
        ToolGovernanceProperties defaults = bindFromApplicationYaml(Map.of());
        assertTrue(defaults.isEnabled());
        assertTrue(defaults.getApprovalTimeoutSeconds() > 0);
        assertFalse(defaults.getApprovalMethods().isEmpty());

        ToolGovernanceProperties overridden = bindFromApplicationYaml(Map.of(
                "cudx.runtime.hitl.enabled", "false",
                "cudx.runtime.hitl.approval-timeout-seconds", "120",
                "cudx.runtime.hitl.approval-methods[0]", "DELETE",
                "cudx.runtime.hitl.approval-methods[1]", "PATCH"
        ));
        assertFalse(overridden.isEnabled());
        assertEquals(120, overridden.getApprovalTimeoutSeconds());
        assertEquals(List.of("DELETE", "PATCH"), overridden.getApprovalMethods());
    }

    private ToolGovernanceProperties bindFromApplicationYaml(Map<String, Object> overrides) throws IOException {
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
        return Binder.get(env).bindOrCreate("cudx.runtime.hitl", ToolGovernanceProperties.class);
    }
}
