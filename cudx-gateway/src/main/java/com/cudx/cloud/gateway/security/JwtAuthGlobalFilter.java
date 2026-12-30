package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.JwtTokenUtil;
import com.cudx.cloud.gateway.filter.AccessLogGlobalFilter;
import com.cudx.cloud.gateway.filter.SkyWalkingTraceIdGlobalFilter;
import com.cudx.cloud.gateway.handler.GatewayErrorResponseHelper;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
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

    private final OAuth2JwtVerifier jwtVerifier;
    private final GatewayAuthProperties authProperties;
    private final InternalAuthSigner internalAuthSigner;
    private final MessageSource messageSource;
    private final ObjectMapper objectMapper;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();
    private GatewayAuthScopeResolver authScopeResolver;

    /**
     * 构造网关全局 JWT 鉴权过滤器（使用默认内部签名器，便于单元测试）。
     *
     * @param jwtVerifier    OAuth2 RS256/JWKS + Redis 活跃会话校验器
     * @param authProperties 网关鉴权白名单与内部拦截路径配置
     */
    public JwtAuthGlobalFilter(OAuth2JwtVerifier jwtVerifier, GatewayAuthProperties authProperties) {
        this(jwtVerifier, authProperties, InternalAuthSigner.defaultEnabled());
    }

    /**
     * 构造带指定内部签名器的网关全局 JWT 鉴权过滤器（兼容既有单元测试）。
     *
     * @param jwtVerifier        OAuth2 RS256/JWKS + Redis 活跃会话校验器
     * @param authProperties     网关鉴权白名单与内部拦截路径配置
     * @param internalAuthSigner 内部服务间身份头 HMAC 签名器
     */
    public JwtAuthGlobalFilter(
            OAuth2JwtVerifier jwtVerifier,
            GatewayAuthProperties authProperties,
            InternalAuthSigner internalAuthSigner) {
        this.jwtVerifier = jwtVerifier;
        this.authProperties = authProperties;
        this.internalAuthSigner = internalAuthSigner != null
                ? internalAuthSigner
                : InternalAuthSigner.defaultEnabled();
        this.messageSource = null;
        this.objectMapper = null;
    }

    /**
     * 构造网关全局 JWT 鉴权过滤器（Spring 自动装配入口，注入多语言消息源）。
     *
     * @param jwtVerifier           OAuth2 RS256/JWKS + Redis 活跃会话校验器
     * @param authProperties        网关鉴权白名单与内部拦截路径配置
     * @param internalAuthSigner    内部服务间身份头 HMAC 签名器
     * @param messageSourceProvider 多语言消息源提供者
     */
    @Autowired
    public JwtAuthGlobalFilter(
            OAuth2JwtVerifier jwtVerifier,
            GatewayAuthProperties authProperties,
            InternalAuthSigner internalAuthSigner,
            ObjectProvider<MessageSource> messageSourceProvider) {
        this.jwtVerifier = jwtVerifier;
        this.authProperties = authProperties;
        this.internalAuthSigner = internalAuthSigner != null
                ? internalAuthSigner
                : InternalAuthSigner.defaultEnabled();
        this.messageSource = messageSourceProvider != null ? messageSourceProvider.getIfAvailable() : null;
        this.objectMapper = null;
    }

    /**
     * 可选注入动态权威权限解析器（实现权限/组织/任职变更秒级生效与大组织集合防 431 裁剪）。
     *
     * @param authScopeResolver 网关动态权限解析器
     */
    @Autowired(required = false)
    public void setAuthScopeResolver(GatewayAuthScopeResolver authScopeResolver) {
        this.authScopeResolver = authScopeResolver;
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
                    headers.remove(AuthHeaderConstants.HEADER_ORG_ID);
                    headers.remove(AuthHeaderConstants.HEADER_ORG_CODE);
                    headers.remove(AuthHeaderConstants.HEADER_DATA_SCOPE);
                    headers.remove(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS);
                    headers.remove(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF);
                    headers.remove(AuthHeaderConstants.HEADER_INTERNAL_TS);
                    headers.remove(AuthHeaderConstants.HEADER_INTERNAL_SIG);
                })
                .build();

        // 优先拦截受保护的内部接口路径，防止外部流量通过网关直达服务间内部端点
        String path = sanitizedRequest.getURI().getPath();
        if (matchesAny(path, authProperties.getBlockedInternalPaths())) {
            logWarnWithTrace(exchange, "已拦截外部访问受保护的内部端点：method={}，path={}",
                    sanitizedRequest.getMethod(), path);
            return writeForbidden(exchange);
        }
        // 命中公开白名单路径时，透传已剥离伪造身份头的纯净请求
        if (matchesAny(path, authProperties.getWhitelist())) {
            return chain.filter(exchange.mutate().request(sanitizedRequest).build());
        }

        // 执行 JWT 验签与动态权限合并，并在通过后重新注入可信身份头与 HMAC 内部签名
        String token = extractToken(sanitizedRequest);
        return jwtVerifier.verify(token)
                .flatMap(this::resolveEffectiveClaims)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(claimsOpt -> {
                    if (claimsOpt.isEmpty()) {
                        logWarnWithTrace(exchange, "JWT 鉴权未通过：method={}，path={}，hasToken={}",
                                sanitizedRequest.getMethod(), path, token != null && !token.isBlank());
                        return writeUnauthorized(exchange);
                    }
                    var claims = claimsOpt.get();
                    exchange.getAttributes().put(AccessLogGlobalFilter.ATTR_AUTH_USER, claims.username());
                    ServerHttpRequest authedRequest = sanitizedRequest.mutate()
                            .headers(headers -> {
                                headers.set(AuthHeaderConstants.HEADER_USER_ID, claims.userId());
                                headers.set(AuthHeaderConstants.HEADER_USER_NAME, claims.username());
                                headers.set(AuthHeaderConstants.HEADER_USER_ROLES, claims.rolesHeaderValue());
                                headers.set(AuthHeaderConstants.HEADER_USER_PERMISSIONS, claims.permissionsHeaderValue());
                                headers.set(AuthHeaderConstants.HEADER_USER_ADMIN, String.valueOf(claims.isAdmin()));
                                headers.set(AuthHeaderConstants.HEADER_TENANT_ID, claims.tenantId());
                                headers.set(AuthHeaderConstants.HEADER_ORG_ID,
                                        claims.activeOrgId() != null ? claims.activeOrgId() : "");
                                headers.set(AuthHeaderConstants.HEADER_ORG_CODE,
                                        claims.activeOrgCode() != null ? claims.activeOrgCode() : "");
                                headers.set(AuthHeaderConstants.HEADER_DATA_SCOPE,
                                        claims.dataScope() != null ? claims.dataScope() : "");
                                applyAllowedOrgHeaders(headers, claims);
                                internalAuthSigner.signHeaders(headers);
                            })
                            .build();
                    return chain.filter(exchange.mutate().request(authedRequest).build());
                });
    }

    /**
     * 若装配了动态权限解析器，则同步最新权威权限并自动处理大组织集合外置引用。
     *
     * @param claims JWT 验签得到的初始声明
     * @return 最新生效的权限声明
     */
    private Mono<JwtTokenUtil.JwtClaims> resolveEffectiveClaims(JwtTokenUtil.JwtClaims claims) {
        if (authScopeResolver == null) {
            return Mono.just(claims);
        }
        return authScopeResolver.resolveLatestClaims(claims);
    }

    /**
     * 向透传请求头写入组织数据权限范围：小集合直接内联 {@code X-Allowed-Org-Ids}，
     * 超阈值大组织树切换为极短 {@code X-Allowed-Org-Ref} 引用，彻底杜绝 HTTP 431 溢出。
     *
     * @param headers 下游转发请求头容器
     * @param claims  最新生效的权限声明
     */
    private void applyAllowedOrgHeaders(HttpHeaders headers, JwtTokenUtil.JwtClaims claims) {
        String ref = claims.allowedOrgRef();
        List<String> allowedOrgs = claims.allowedOrgIds() != null ? claims.allowedOrgIds() : List.of();
        if (ref != null && !ref.isBlank()) {
            headers.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, "");
            headers.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF, ref.trim());
            return;
        }
        if (allowedOrgs.size() > AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS) {
            headers.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, "");
            headers.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF,
                    AuthScopeCacheConstants.computeOrgSetRef(allowedOrgs));
            return;
        }
        headers.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, claims.allowedOrgIdsHeaderValue());
    }

    /**
     * 判断请求路径是否命中配置的 Ant 路径规则列表。
     *
     * @param path     当前请求路径
     * @param patterns Ant 通配符规则列表
     * @return 任意规则匹配则返回 {@code true}
     */
    private boolean matchesAny(String path, List<String> patterns) {
        if (path == null || patterns == null || patterns.isEmpty()) {
            return false;
        }
        for (String pattern : patterns) {
            if (pattern != null && !pattern.isBlank() && pathMatcher.match(pattern.trim(), path)) {
                return true;
            }
        }
        return false;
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
     * 向客户端写入 401 未认证多语言 JSON 错误响应。
     *
     * @param exchange 当前请求交换上下文
     * @return 异步写出完成信号
     */
    private Mono<Void> writeUnauthorized(ServerWebExchange exchange) {
        return GatewayErrorResponseHelper.writeError(
                // 未登录或会话已过期，请重新登录
                exchange, CommonErrorCode.UNAUTHORIZED, messageSource, objectMapper);
    }

    /**
     * 向客户端写入 403 禁止访问内部接口的多语言 JSON 错误响应。
     *
     * @param exchange 当前请求交换上下文
     * @return 异步写出完成信号
     */
    private Mono<Void> writeForbidden(ServerWebExchange exchange) {
        return GatewayErrorResponseHelper.writeError(
                // 禁止从外部直接访问内部服务接口
                exchange, CommonErrorCode.GATEWAY_INTERNAL_FORBIDDEN, messageSource, objectMapper);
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
