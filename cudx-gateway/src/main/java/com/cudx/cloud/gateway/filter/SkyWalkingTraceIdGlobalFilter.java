package com.cudx.cloud.gateway.filter;

import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 可选 SkyWalking TraceId 响应头透传过滤器。
 * 仅在挂载 SkyWalking Java Agent 且产生有效 TraceId 时，将 X-Trace-Id 写入响应头，
 * 便于通过响应头在 SkyWalking UI 与各微服务日志中精准检索同一链路。
 */
@Component
@ConditionalOnProperty(
        prefix = "cudx.observability.skywalking",
        name = "response-trace-id-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class SkyWalkingTraceIdGlobalFilter implements GlobalFilter, Ordered {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String traceId = TraceContext.traceId();
        if (isValidTraceId(traceId)) {
            exchange.getResponse().getHeaders().set(TRACE_ID_HEADER, traceId);
        }
        return chain.filter(exchange);
    }

    private boolean isValidTraceId(String traceId) {
        return traceId != null
                && !traceId.isBlank()
                && !"N/A".equalsIgnoreCase(traceId)
                && !"Ignored_Trace".equalsIgnoreCase(traceId);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
