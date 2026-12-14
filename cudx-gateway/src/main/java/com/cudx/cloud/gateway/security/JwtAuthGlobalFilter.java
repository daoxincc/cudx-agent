package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.gateway.filter.AccessLogGlobalFilter;
import com.cudx.cloud.gateway.filter.SkyWalkingTraceIdGlobalFilter;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * 网关全局 JWT 鉴权过滤器：
 * <ol>
 *   <li>无条件剥离客户端伪造的 {@code X-User-*} / {@code X-Tenant-Id} 请求头；</li>
 *   <li>放行 CORS 预检（OPTIONS）与登录接口 {@code /api/v1/auth/login}；</li>
 *   <li>校验 {@code Authorization: Bearer <jwt>}，通过后向内部微服务透传可信的 {@code X-User-Id} / {@code X-User-Roles} 等身份头。</li>
 * </ol>
 */
@Slf4j
@Component
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    private static final byte[] UNAUTHORIZED_BODY =
            "{\"code\":401,\"message\":\"未登录或登录已过期，请重新登录\",\"data\":null}"
                    .getBytes(StandardCharsets.UTF_8);

    private static final byte[] FORBIDDEN_INTERNAL_BODY =
            "{\"code\":403,\"message\":\"禁止从外部网关直接访问内部服务接口\",\"data\":null}"
                    .getBytes(StandardCharsets.UTF_8);

    private final OAuth2JwtVerifier jwtVerifier;

    /**
     * 构造网关全局 JWT 鉴权过滤器。
     *
     * @param jwtVerifier OAuth2 RS256/JWKS + Redis 活跃会话校验器
     */
    public JwtAuthGlobalFilter(OAuth2JwtVerifier jwtVerifier) {
        this.jwtVerifier = jwtVerifier;
    }

    /**
     * 执行网关全局鉴权：剥离外部伪造身份头、拦截内部审计路径、放行白名单并校验 JWT 透传可信身份头。
     *
     * @param exchange 当前请求交换上下文
     * @param chain    网关过滤器链
     * @return 异步完成信号
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (request.getMethod() == HttpMethod.OPTIONS) {
            return chain.filter(exchange);
        }

        // 先剥离客户端可能伪造的内部身份请求头
        ServerHttpRequest sanitizedRequest = request.mutate()
                .headers(headers -> {
                    headers.remove(AuthHeaderConstants.HEADER_USER_ID);
                    headers.remove(AuthHeaderConstants.HEADER_USER_NAME);
                    headers.remove(AuthHeaderConstants.HEADER_USER_ROLES);
                    headers.remove(AuthHeaderConstants.HEADER_USER_PERMISSIONS);
                    headers.remove(AuthHeaderConstants.HEADER_USER_ADMIN);
                    headers.remove(AuthHeaderConstants.HEADER_TENANT_ID);
                })
                .build();

        String path = sanitizedRequest.getURI().getPath();
        if (path != null && (path.startsWith("/api/v1/audit/internal/") || path.startsWith("/api/v1/system/internal/"))) {
            logWarnWithTrace(exchange, "Blocked external access to internal endpoint: method={}, path={}",
                    sanitizedRequest.getMethod(), path);
            return writeForbidden(exchange.getResponse());
        }
        if (isWhitelisted(path)) {
            return chain.filter(exchange.mutate().request(sanitizedRequest).build());
        }

        String token = extractToken(sanitizedRequest);
        return jwtVerifier.verify(token)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(claimsOpt -> {
                    if (claimsOpt.isEmpty()) {
                        logWarnWithTrace(exchange, "JWT auth rejected: method={}, path={}, hasToken={}",
                                sanitizedRequest.getMethod(), path, token != null && !token.isBlank());
                        return writeUnauthorized(exchange.getResponse());
                    }
                    var claims = claimsOpt.get();
                    exchange.getAttributes().put(AccessLogGlobalFilter.ATTR_AUTH_USER, claims.username());
                    ServerHttpRequest authedRequest = sanitizedRequest.mutate()
                            .header(AuthHeaderConstants.HEADER_USER_ID, claims.userId())
                            .header(AuthHeaderConstants.HEADER_USER_NAME, claims.username())
                            .header(AuthHeaderConstants.HEADER_USER_ROLES, claims.rolesHeaderValue())
                            .header(AuthHeaderConstants.HEADER_USER_PERMISSIONS, claims.permissionsHeaderValue())
                            .header(AuthHeaderConstants.HEADER_USER_ADMIN, String.valueOf(claims.isAdmin()))
                            .header(AuthHeaderConstants.HEADER_TENANT_ID, claims.tenantId())
                            .build();
                    return chain.filter(exchange.mutate().request(authedRequest).build());
                });
    }

    /**
     * 判断请求路径是否位于免登录白名单中（OAuth2 协议端点、登录刷新登出、公开文件、健康检查、Swagger 文档等）。
     *
     * @param path 请求路径
     * @return 命中白名单返回 {@code true}
     */
    private boolean isWhitelisted(String path) {
        if (path == null) return false;
        return path.equals("/api/v1/auth/login")
                || path.equals("/api/v1/auth/refresh")
                || path.equals("/api/v1/auth/logout")
                || path.equals("/api/v1/crypto/public-key")
                || path.equals("/login")
                || path.startsWith("/oauth2/")
                || path.startsWith("/.well-known/")
                || path.startsWith("/api/v1/files/public/")
                || path.startsWith("/actuator/")
                || path.equals("/doc.html")
                || path.equals("/swagger-ui.html")
                || path.equals("/favicon.ico")
                || path.startsWith("/swagger-ui/")
                || path.startsWith("/webjars/")
                || path.startsWith("/v3/api-docs/")
                || path.endsWith("/v3/api-docs")
                || path.contains("/v3/api-docs/");
    }

    /**
     * 从 {@code Authorization: Bearer ...} 请求头或 {@code access_token} 查询参数中提取 JWT 令牌。
     *
     * @param request 网关入站请求
     * @return 提取到的 JWT 字符串，未提供时返回 {@code null}
     */
    private String extractToken(ServerHttpRequest request) {
        String authHeader = request.getHeaders().getFirst(AuthHeaderConstants.AUTHORIZATION);
        if (authHeader != null && authHeader.startsWith(AuthHeaderConstants.BEARER_PREFIX)) {
            return authHeader.substring(AuthHeaderConstants.BEARER_PREFIX.length()).trim();
        }
        String queryToken = request.getQueryParams().getFirst("access_token");
        return queryToken != null ? queryToken.trim() : null;
    }

    /**
     * 向客户端写入 401 未认证 JSON 错误响应。
     *
     * @param response 网关响应对象
     * @return 异步写出完成信号
     */
    private Mono<Void> writeUnauthorized(ServerHttpResponse response) {
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        DataBuffer buffer = response.bufferFactory().wrap(UNAUTHORIZED_BODY);
        return response.writeWith(Mono.just(buffer));
    }

    /**
     * 向客户端写入 403 禁止访问内部接口的 JSON 错误响应。
     *
     * @param response 网关响应对象
     * @return 异步写出完成信号
     */
    private Mono<Void> writeForbidden(ServerHttpResponse response) {
        response.setStatusCode(HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        DataBuffer buffer = response.bufferFactory().wrap(FORBIDDEN_INTERNAL_BODY);
        return response.writeWith(Mono.just(buffer));
    }

    /**
     * 临时注入当前请求的 TraceId 到 MDC 后输出警告日志。
     *
     * @param exchange 当前请求交换上下文
     * @param format   日志模板
     * @param args     日志参数
     */
    private void logWarnWithTrace(ServerWebExchange exchange, String format, Object... args) {
        String traceId = exchange.getAttribute(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID);
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(CudxTraceIdConverter.MDC_TRACE_ID_KEY, traceId);
        }
        try {
            log.warn(format, args);
        } finally {
            MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
        }
    }

    /**
     * 返回过滤器执行顺序（位于业务路由转发前的高优先级）。
     *
     * @return 过滤器优先级序号
     */
    @Override
    public int getOrder() {
        return -100;
    }
}
