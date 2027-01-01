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
            "accesstoken", "refreshtoken", "idtoken", "token", "password", "pwd", "secret",
            "clientsecret", "apikey", "authorization"
    );

    /**
     * 单次请求的访问日志上下文快照。
     *
     * @param method         HTTP 请求方法
     * @param path           原始请求路径
     * @param sanitizedQuery 脱敏后的查询参数字符串
     * @param clientIp       客户端真实 IP
     * @param startNanos     请求进入时的纳秒时间戳
     */
    private record AccessLogContext(
            HttpMethod method,
            String path,
            String sanitizedQuery,
            String clientIp,
            long startNanos
    ) {
    }

    /**
     * 拦截网关请求并在响应完成或出错时输出结构化访问日志。
     *
     * @param exchange 当前请求交换上下文
     * @param chain    网关过滤器链
     * @return 异步完成信号
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        AccessLogContext ctx = new AccessLogContext(
                request.getMethod(),
                request.getURI().getRawPath(),
                formatSanitizedQuery(request.getQueryParams()),
                exchange.getAttributeOrDefault(ClientIpGlobalFilter.ATTR_CLIENT_IP, "-"),
                System.nanoTime()
        );

        return chain.filter(exchange)
                .doOnError(error -> logAccess(exchange, ctx, SignalType.ON_ERROR, error))
                .doFinally(signalType -> {
                    if (signalType != SignalType.ON_ERROR) {
                        logAccess(exchange, ctx, signalType, null);
                    }
                });
    }

    /**
     * 按响应状态码与异常情况分级输出网关访问日志，并临时注入 MDC TraceId。
     *
     * @param exchange   当前请求交换上下文
     * @param ctx        请求入口记录的访问日志上下文
     * @param signalType Reactor 终止信号类型
     * @param error      处理过程中抛出的异常（无异常时为 {@code null}）
     */
    private void logAccess(
            ServerWebExchange exchange,
            AccessLogContext ctx,
            SignalType signalType,
            Throwable error
    ) {
        long costMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - ctx.startNanos());
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        boolean clientCancelled = (signalType == SignalType.CANCEL);
        int status = statusCode != null ? statusCode.value() : (error != null ? 500 : (clientCancelled ? 499 : 200));

        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String routeId = route != null ? route.getId() : "-";

        URI targetUri = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        String target = targetUri != null ? targetUri.getScheme() + "://" + targetUri.getAuthority() + targetUri.getRawPath() : "-";

        String user = exchange.getAttributeOrDefault(ATTR_AUTH_USER, "anonymous");
        String traceId = exchange.getAttribute(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID);
        String fullPath = ctx.sanitizedQuery().isEmpty() ? ctx.path() : ctx.path() + "?" + ctx.sanitizedQuery();
        String methodName = ctx.method() != null ? ctx.method().name() : "-";
        String clientIp = ctx.clientIp();

        if (traceId != null && !traceId.isBlank()) {
            MDC.put(CudxTraceIdConverter.MDC_TRACE_ID_KEY, traceId);
        }
        try {
            if (isNoisyRequest(ctx.method(), ctx.path()) && status < 400 && error == null && !clientCancelled) {
                log.debug("网关访问 {} {} | route={} | status={} | cost={}ms | user={} | ip={}",
                        methodName, fullPath, routeId, status, costMs, user, clientIp);
                return;
            }

            if (error != null) {
                // 异常消息及其原因链可能携带完整请求地址，访问日志仅记录异常类型。
                log.error("网关访问异常 {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={} | error={}",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp, error.getClass().getName());
            } else if (clientCancelled) {
                log.warn("网关访问中断 {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={} | signal=CANCEL | clientAborted=true",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp);
            } else if (status >= 500) {
                log.error("网关服务端错误 {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={} | signal={}",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp, signalType);
            } else if (status >= 400) {
                log.warn("网关客户端错误 {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={} | signal={}",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp, signalType);
            } else {
                log.info("网关访问 {} {} | route={} | target={} | status={} | cost={}ms | user={} | ip={}",
                        methodName, fullPath, routeId, target, status, costMs, user, clientIp);
            }
        } finally {
            MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
        }
    }

    /**
     * 判断请求是否属于低价值噪音请求（如 OPTIONS 预检、静态图标及 Swagger 资源）。
     *
     * @param method HTTP 请求方法
     * @param path   请求路径
     * @return 属于噪音请求返回 {@code true}
     */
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

    /**
     * 格式化查询参数并对敏感参数键对应的值进行掩码脱敏。
     *
     * @param queryParams 请求查询参数映射
     * @return 脱敏后的查询参数字符串
     */
    private String formatSanitizedQuery(MultiValueMap<String, String> queryParams) {
        if (queryParams == null || queryParams.isEmpty()) {
            return "";
        }
        return queryParams.entrySet().stream()
                .map(entry -> {
                    String key = entry.getKey();
                    boolean sensitive = key != null && SENSITIVE_QUERY_KEYS.contains(
                            key.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT));
                    String value = sensitive ? "***" : String.join(",", entry.getValue());
                    return key + "=" + value;
                })
                .collect(Collectors.joining("&"));
    }

    /**
     * 返回过滤器执行顺序（紧随 TraceId 与客户端 IP 过滤器之后）。
     *
     * @return 过滤器优先级序号
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }
}
