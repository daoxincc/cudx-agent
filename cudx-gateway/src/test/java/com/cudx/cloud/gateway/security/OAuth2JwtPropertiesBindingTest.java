package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.JwtTokenUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.cloud.client.loadbalancer.reactive.ReactorLoadBalancerExchangeFilterFunction;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link OAuth2JwtProperties} 真实 {@code application.yml} 配置绑定与升级兼容契约测试。
 * <p>
 * 明确兼容契约：{@code cudx.oauth2.scope-refresh-fail-open}（环境变量 {@code CUDX_OAUTH2_SCOPE_REFRESH_FAIL_OPEN}）
 * 在未配置时保持 {@code null}，自动沿用 {@code cudx.oauth2.session-redis-fail-open}；
 * 显式配置为 {@code true}/{@code false} 时独立生效，优先级高于旧会话开关。
 */
class OAuth2JwtPropertiesBindingTest {

    @Test
    @DisplayName("真实 YAML 绑定：旧严格模式（session-redis-fail-open=false）且未配置新开关时，权限刷新失败必须拒绝使用旧授权")
    void yamlBinding_strictSessionModeWithoutNewSwitch_inheritsFailClosed() throws IOException {
        OAuth2JwtProperties props = bindFromApplicationYaml(Map.of(
                "cudx.oauth2.session-redis-fail-open", "false"
        ));

        assertFalse(props.isSessionRedisFailOpen());
        assertNull(props.getScopeRefreshFailOpen(),
                "未配置 CUDX_OAUTH2_SCOPE_REFRESH_FAIL_OPEN 时必须绑定为 null，不得被 YAML 默认值覆盖");
        assertFalse(props.resolveScopeRefreshFailOpen(),
                "沿用升级前严格策略时，动态权限刷新应保持 Fail-Closed");

        GatewayAuthScopeResolver resolver = buildRedisFailingResolver(props);
        assertNull(resolver.resolveLatestClaims(sampleClaims()).block(),
                "权限刷新失败时应拒绝沿用旧 JWT 授权");
    }

    @Test
    @DisplayName("真实 YAML 绑定：显式通过环境变量将新开关设为 false 时，即使旧开关为 true 仍严格拒绝")
    void yamlBinding_explicitStrictNewSwitch_overridesFailOpenSessionMode() throws IOException {
        OAuth2JwtProperties props = bindFromApplicationYaml(Map.of(
                "cudx.oauth2.session-redis-fail-open", "true",
                "CUDX_OAUTH2_SCOPE_REFRESH_FAIL_OPEN", "false"
        ));

        assertTrue(props.isSessionRedisFailOpen());
        assertEquals(Boolean.FALSE, props.getScopeRefreshFailOpen());
        assertFalse(props.resolveScopeRefreshFailOpen());

        GatewayAuthScopeResolver resolver = buildRedisFailingResolver(props);
        assertNull(resolver.resolveLatestClaims(sampleClaims()).block());
    }

    @Test
    @DisplayName("真实 YAML 绑定：显式通过环境变量将新开关设为 true 时，即使旧开关为 false 仍允许回退旧授权")
    void yamlBinding_explicitFailOpenNewSwitch_overridesStrictSessionMode() throws IOException {
        OAuth2JwtProperties props = bindFromApplicationYaml(Map.of(
                "cudx.oauth2.session-redis-fail-open", "false",
                "CUDX_OAUTH2_SCOPE_REFRESH_FAIL_OPEN", "true"
        ));

        assertFalse(props.isSessionRedisFailOpen());
        assertEquals(Boolean.TRUE, props.getScopeRefreshFailOpen());
        assertTrue(props.resolveScopeRefreshFailOpen());

        GatewayAuthScopeResolver resolver = buildRedisFailingResolver(props);
        JwtTokenUtil.JwtClaims fallback = resolver.resolveLatestClaims(sampleClaims()).block();
        assertNotNull(fallback, "显式开启 scope-refresh-fail-open=true 时应允许回退旧 JWT 声明");
        assertEquals(DataScopeType.ORG.name(), fallback.dataScope());
    }

    @Test
    @DisplayName("真实 YAML 绑定：新旧开关均未配置时默认沿用 session-redis-fail-open=true")
    void yamlBinding_neitherSwitchConfigured_defaultsToFailOpen() throws IOException {
        OAuth2JwtProperties props = bindFromApplicationYaml(Map.of());

        assertTrue(props.isSessionRedisFailOpen());
        assertNull(props.getScopeRefreshFailOpen());
        assertTrue(props.resolveScopeRefreshFailOpen());
    }

    private OAuth2JwtProperties bindFromApplicationYaml(Map<String, Object> overrides) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        // 移除可能受宿主机环境变量影响的同名键，保持测试确定性
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);

        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> yamlSources = loader.load(
                "application.yml", new ClassPathResource("application.yml"));
        for (PropertySource<?> source : yamlSources) {
            env.getPropertySources().addLast(source);
        }
        if (!overrides.isEmpty()) {
            env.getPropertySources().addFirst(new MapPropertySource("test-overrides", overrides));
        }

        return Binder.get(env)
                .bindOrCreate("cudx.oauth2", OAuth2JwtProperties.class);
    }

    @SuppressWarnings("unchecked")
    private GatewayAuthScopeResolver buildRedisFailingResolver(OAuth2JwtProperties props) {
        ReactiveStringRedisTemplate redisTemplate = mock(ReactiveStringRedisTemplate.class);
        ReactiveValueOperations<String, String> valueOps = mock(ReactiveValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.multiGet(any())).thenReturn(Mono.error(new RuntimeException("redis unavailable")));

        ReactorLoadBalancerExchangeFilterFunction passthroughLb =
                new ReactorLoadBalancerExchangeFilterFunction(null, List.of()) {
                    @Override
                    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
                        return next.exchange(request);
                    }
                };
        return new GatewayAuthScopeResolver(passthroughLb, redisTemplate, props, new ObjectMapper());
    }

    private JwtTokenUtil.JwtClaims sampleClaims() {
        long now = Instant.now().getEpochSecond();
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        return new JwtTokenUtil.JwtClaims(
                userId.toString(),
                "alice",
                "爱丽丝",
                "tenant-1",
                List.of("MANAGER"),
                List.of("sys:user:list"),
                false,
                now,
                now + 3600,
                orgId.toString(),
                "ORG_A",
                DataScopeType.ORG.name(),
                List.of(orgId.toString()),
                ""
        );
    }
}
