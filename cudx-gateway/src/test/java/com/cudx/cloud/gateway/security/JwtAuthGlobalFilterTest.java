package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.JwtTokenUtil;
import com.cudx.cloud.gateway.filter.AccessLogGlobalFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JwtAuthGlobalFilter} 网关权限隔离、内部路径拦截与伪造请求头剥离单元测试。
 */
@ExtendWith(MockitoExtension.class)
class JwtAuthGlobalFilterTest {

    @Mock
    private OAuth2JwtVerifier jwtVerifier;

    private JwtAuthGlobalFilter filter;

    @BeforeEach
    void setUp() {
        GatewayAuthProperties props = new GatewayAuthProperties();
        props.setWhitelist(List.of("/api/v1/auth/login", "/oauth2/**"));
        props.setBlockedInternalPaths(List.of("/api/v1/internal/**", "/api/v1/system/internal/**"));
        filter = new JwtAuthGlobalFilter(jwtVerifier, props);
    }

    @Test
    @DisplayName("CORS OPTIONS 预检请求直接放行，不触发 JWT 校验")
    void filter_allowsOptionsPreflight() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.options("/api/v1/system/users").build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            forwarded.set(ex);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        assertNotNull(forwarded.get());
        verify(jwtVerifier, never()).verify(any());
    }

    @Test
    @DisplayName("外部访问 blocked-internal-paths 内部接口时返回 403 并阻断转发")
    void filter_blocksInternalPaths() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/system/internal/auth/user").build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            forwarded.set(ex);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        assertNull(forwarded.get());
        assertEquals(HttpStatus.FORBIDDEN, exchange.getResponse().getStatusCode());
        verify(jwtVerifier, never()).verify(any());
    }

    @Test
    @DisplayName("命中白名单时放行请求，但无条件剥离客户端伪造的所有 X-User-*/X-Tenant-Id/X-Org-* 头")
    void filter_stripsSpoofedHeadersOnWhitelist() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/login")
                        .header(AuthHeaderConstants.HEADER_USER_ID, "spoofed-admin")
                        .header(AuthHeaderConstants.HEADER_USER_ADMIN, "true")
                        .header(AuthHeaderConstants.HEADER_TENANT_ID, "other-tenant")
                        .header(AuthHeaderConstants.HEADER_DATA_SCOPE, "ALL")
                        .header(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, "org-1,org-2")
                        .build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            forwarded.set(ex);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        assertNotNull(forwarded.get());
        ServerHttpRequest downstream = forwarded.get().getRequest();
        assertNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_USER_ID));
        assertNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_USER_ADMIN));
        assertNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_TENANT_ID));
        assertNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_DATA_SCOPE));
        assertNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS));
        assertNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_INTERNAL_TS));
        assertNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_INTERNAL_SIG));
    }

    @Test
    @DisplayName("未携带有效 JWT 或验签失败时返回 401")
    void filter_rejectsInvalidTokenWith401() {
        when(jwtVerifier.verify("bad-token")).thenReturn(Mono.empty());
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/workflow/instances")
                        .header(AuthHeaderConstants.AUTHORIZATION, "Bearer bad-token")
                        .build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertNull(forwarded.get());
        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
    }

    @Test
    @DisplayName("有效 JWT 验签通过后覆盖注入可信身份头、数据权限范围及访问日志用户名属性")
    void filter_injectsTrustedHeadersAfterValidJwt() {
        long now = Instant.now().getEpochSecond();
        JwtTokenUtil.JwtClaims claims = new JwtTokenUtil.JwtClaims(
                "u-42", "alice", "爱丽丝", "tenant-1",
                List.of("APPROVER"), List.of("wf:task:handle", "wf:instance:read"),
                false, now, now + 3600,
                "org-100", "FINANCE", DataScopeType.ORG_AND_CHILD.name(),
                List.of("org-100", "org-101")
        );
        when(jwtVerifier.verify("valid-jwt")).thenReturn(Mono.just(claims));

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/workflow/tasks?access_token=valid-jwt")
                        .header(AuthHeaderConstants.HEADER_USER_ADMIN, "true")
                        .build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertNotNull(forwarded.get());
        ServerHttpRequest downstream = forwarded.get().getRequest();
        assertEquals("u-42", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_USER_ID));
        assertEquals("alice", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_USER_NAME));
        assertEquals("APPROVER", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_USER_ROLES));
        assertEquals("wf:task:handle,wf:instance:read",
                downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_USER_PERMISSIONS));
        assertEquals("false", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_USER_ADMIN));
        assertEquals("tenant-1", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_TENANT_ID));
        assertEquals("org-100", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_ORG_ID));
        assertEquals("FINANCE", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_ORG_CODE));
        assertEquals("ORG_AND_CHILD", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_DATA_SCOPE));
        assertEquals("org-100,org-101",
                downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS));
        assertNotNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_INTERNAL_TS));
        assertNotNull(downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_INTERNAL_SIG));
        assertEquals(true, InternalAuthSigner.defaultEnabled().verify(downstream.getHeaders()::getFirst));
        assertEquals("alice", forwarded.get().getAttribute(AccessLogGlobalFilter.ATTR_AUTH_USER));
    }

    @Test
    @DisplayName("安全对抗：即使白名单误配了内部路径，blocked-internal-paths 仍必须优先拦截返回 403")
    void filter_blockedInternalPathTakesPrecedenceOverWhitelist() {
        GatewayAuthProperties conflictProps = new GatewayAuthProperties();
        conflictProps.setWhitelist(List.of("/api/v1/system/internal/**"));
        conflictProps.setBlockedInternalPaths(List.of("/api/v1/system/internal/**"));
        JwtAuthGlobalFilter strictFilter = new JwtAuthGlobalFilter(jwtVerifier, conflictProps);

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/system/internal/auth/user").build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();

        strictFilter.filter(exchange, ex -> {
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertNull(forwarded.get());
        assertEquals(HttpStatus.FORBIDDEN, exchange.getResponse().getStatusCode());
        verify(jwtVerifier, never()).verify(any());
    }

    @Test
    @DisplayName("安全对抗：客户端在受控请求中伪造 X-Internal-Sig 与跨租户头时，必须被网关彻底覆写为合法签名")
    void filter_overwritesClientSpoofedInternalSignatureAndTenantHeaders() {
        long now = Instant.now().getEpochSecond();
        JwtTokenUtil.JwtClaims claims = new JwtTokenUtil.JwtClaims(
                "u-real", "real_user", "真实用户", "tenant-real",
                List.of("USER"), List.of("sys:user:read"),
                false, now, now + 3600,
                "org-real", "ORG_REAL", DataScopeType.SELF.name(),
                List.of("org-real")
        );
        when(jwtVerifier.verify("real-jwt")).thenReturn(Mono.just(claims));

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/system/users")
                        .header(AuthHeaderConstants.AUTHORIZATION, "Bearer real-jwt")
                        .header(AuthHeaderConstants.HEADER_USER_ID, "spoofed-root")
                        .header(AuthHeaderConstants.HEADER_TENANT_ID, "spoofed-tenant")
                        .header(AuthHeaderConstants.HEADER_INTERNAL_TS, "1000000000")
                        .header(AuthHeaderConstants.HEADER_INTERNAL_SIG, "forged-sig")
                        .build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertNotNull(forwarded.get());
        ServerHttpRequest downstream = forwarded.get().getRequest();
        assertEquals("u-real", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_USER_ID));
        assertEquals("tenant-real", downstream.getHeaders().getFirst(AuthHeaderConstants.HEADER_TENANT_ID));
        assertEquals(true, InternalAuthSigner.defaultEnabled().verify(downstream.getHeaders()::getFirst));
    }
}
