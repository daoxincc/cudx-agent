package com.cudx.cloud.gateway.filter;

import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 网关全局访问日志过滤器：
 * 记录所有入站请求的路由、转发目标、状态码、耗时、客户端 IP 与认证用户，
 * 自动脱敏敏感查询参数，且零缓冲不阻塞 SSE 流式响应。
 */
@Slf4j
@Component
@ConditionalOnProperty(
        prefix = "cudx.gateway.access-log",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class AccessLogGlobalFilter implements GlobalFilter, Ordered {

    public static final String ATTR_AUTH_USER = "cudx.auth.user";

    private static final Set<String> SENSITIVE_QUERY_KEYS = Set.of(
            "access_token", "token", "password", "pwd", "secret", "api_key", "apikey", "authorization"
    );

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long startNanos = System.nanoTime();
        ServerHttpRequest request = exchange.getRequest();
        HttpMethod method = request.getMethod();
        String path = request.getURI().getRawPath();
        String sanitizedQuery = formatSanitizedQuery(request.getQueryParams());
        String clientIp = exchange.getAttributeOrDefault(ClientIpGlobalFilter.ATTR_CLIENT_IP, "-");

        return chain.filter(exchange)
                .doOnError(error -> logAccess(exchange, method, path, sanitizedQuery, clientIp, startNanos, SignalType.ON_ERROR, error))
                .doFinally(signalType -> {
                    if (signalType != SignalType.ON_ERROR) {
                        logAccess(exchange, method, path, sanitizedQuery, clientIp, startNanos, signalType, null);
                    }
                });
    }

    private void logAccess(
            ServerWebExchange exchange,
            HttpMethod method,
            String path,
            String sanitizedQuery,
            String clientIp,
            long startNanos,
            SignalType signalType,
            Throwable error
    ) {
        long costMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        int status = statusCode != null ? statusCode.value() : (error != null ? 500 : 200);

        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String routeId = route != null ? route.getId() : "-";

        URI targetUri = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        String target = targetUri != null ? targetUri.getScheme() + "://" + targetUri.getAuthority() + targetUri.getRawPath() : "-";

        String user = exchange.getAttributeOrDefault(ATTR_AUTH_USER, "anonymous");
        String traceId = exchange.getAttribute(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID);
        String fullPath = sanitizedQuery.isEmpty() ? path : path + "?" + sanitizedQuery;
        String methodName = method != null ? method.name() : "-";

        if (traceId != null && !traceId.isBlank()) {
            MDC.put(CudxTraceIdConverter.MDC_TRACE_ID_KEY, traceId);
        }
        try {
            if (isNoisyRequest(method, path) && status < 400 && error == null) {
                log.debug("GATEWAY {} {} | route={} | status={} | cost={}ms | user={} | ip={}",
                        methodName, fullPath, routeId, status, costMs, user, clientIp);
                return;
            }

            if (error != null) {
                log.error("GATEWAY {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={} | error={}",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp, error.getMessage(), error);
            } else if (status >= 500) {
                log.error("GATEWAY {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={} | signal={}",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp, signalType);
            } else if (status >= 400) {
                log.warn("GATEWAY {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={} | signal={}",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp, signalType);
            } else {
                log.info("GATEWAY {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={}",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp);
            }
        } finally {
            MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
        }
    }

    private boolean isNoisyRequest(HttpMethod method, String path) {
        if (method == HttpMethod.OPTIONS) {
            return true;
        }
        if (path == null) {
            return false;
        }
        return path.equals("/favicon.ico")
                || path.startsWith("/webjars/")
                || path.startsWith("/swagger-ui/");
    }

    private String formatSanitizedQuery(MultiValueMap<String, String> queryParams) {
        if (queryParams == null || queryParams.isEmpty()) {
            return "";
        }
        return queryParams.entrySet().stream()
                .map(entry -> {
                    String key = entry.getKey();
                    boolean sensitive = key != null && SENSITIVE_QUERY_KEYS.contains(key.toLowerCase(Locale.ROOT));
                    String value = sensitive ? "***" : String.join(",", entry.getValue());
                    return key + "=" + value;
                })
                .collect(Collectors.joining("&"));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }
}
