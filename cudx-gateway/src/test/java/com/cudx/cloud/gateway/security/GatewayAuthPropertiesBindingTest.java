package com.cudx.cloud.gateway.security;

import com.cudx.cloud.gateway.crypto.GatewayCryptoProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.AntPathMatcher;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 网关真实 {@code application.yml} 的 {@link GatewayAuthProperties} 与 {@link GatewayCryptoProperties} 绑定测试。
 */
class GatewayAuthPropertiesBindingTest {

    private final AntPathMatcher matcher = new AntPathMatcher();

    @Test
    @DisplayName("真实 YAML 绑定：内部屏蔽路径与免登录白名单完整加载，且关键内部路径全部受保护且不与白名单冲突")
    void yamlBinding_loadsBlockedInternalPathsAndWhitelistCleanly() throws IOException {
        StandardEnvironment env = loadApplicationYaml(Map.of(
                "CUDX_JWT_SECRET", "gateway-prod-jwt-secret-override-2026"
        ));

        GatewayAuthProperties authProps = Binder.get(env)
                .bindOrCreate("cudx.auth", GatewayAuthProperties.class);
        assertEquals("gateway-prod-jwt-secret-override-2026", authProps.getJwtSecret());
        assertTrue(authProps.getBlockedInternalPaths().size() >= 15,
                "blocked-internal-paths 应完整绑定所有内部路径规则");
        assertTrue(authProps.getWhitelist().size() >= 15,
                "whitelist 应完整绑定所有免登录公开路径");

        List<String> mustBeBlocked = List.of(
                "/api/v1/system/internal/auth/user",
                "/api/v1/audit/internal/events",
                "/api/v1/workflow/internal/trigger",
                "/api/v1/agents/internal/runtime",
                "/api/v1/models/runtime/resolve",
                "/api/v1/job-executor/run"
        );
        for (String path : mustBeBlocked) {
            boolean blocked = authProps.getBlockedInternalPaths().stream()
                    .anyMatch(pattern -> matcher.match(pattern, path));
            boolean whitelisted = authProps.getWhitelist().stream()
                    .anyMatch(pattern -> matcher.match(pattern, path));
            assertTrue(blocked, "内部路径必须命中 blocked-internal-paths: " + path);
            assertFalse(whitelisted, "内部路径严禁意外命中 whitelist: " + path);
        }
    }

    @Test
    @DisplayName("真实 YAML 绑定：GatewayCryptoProperties 默认开启并支持属性覆盖")
    void yamlBinding_cryptoPropertiesDefaultsAndOverrides() throws IOException {
        StandardEnvironment env = loadApplicationYaml(Map.of(
                "cudx.crypto.enabled", "false",
                "cudx.crypto.max-body-bytes", "524288"
        ));

        GatewayCryptoProperties cryptoProps = Binder.get(env)
                .bindOrCreate("cudx.crypto", GatewayCryptoProperties.class);
        assertFalse(cryptoProps.isEnabled());
        assertEquals(524288, cryptoProps.getMaxBodyBytes());
    }

    private StandardEnvironment loadApplicationYaml(Map<String, Object> overrides) throws IOException {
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
        return env;
    }
}
