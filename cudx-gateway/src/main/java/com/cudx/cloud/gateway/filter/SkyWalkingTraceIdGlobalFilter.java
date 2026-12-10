package com.cudx.cloud.gateway.filter;

import cn.hutool.core.util.IdUtil;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 全链路 TraceId 透传过滤器：
 * 优先使用 SkyWalking Agent 产生的真实 TraceId；若未挂载 Agent，则复用入站 X-Trace-Id 或通过 Hutool 雪花算法生成全局唯一 TraceId，
 * 统一透传至下游微服务请求头与 HTTP 响应头，支撑跨服务日志与审计链路一键关联。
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
    public static final String ATTR_TRACE_ID = "cudx.trace.id";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String traceId = resolveTraceId(exchange.getRequest());
        exchange.getAttributes().put(ATTR_TRACE_ID, traceId);
        exchange.getResponse().getHeaders().set(TRACE_ID_HEADER, traceId);
        ServerHttpRequest mutatedRequest = exchange.getRequest().mutate()
                .header(TRACE_ID_HEADER, traceId)
                .build();
        return chain.filter(exchange.mutate().request(mutatedRequest).build());
    }

    private String resolveTraceId(ServerHttpRequest request) {
        try {
            String swTraceId = TraceContext.traceId();
            if (isValidTraceId(swTraceId)) {
                return swTraceId;
            }
        } catch (LinkageError | RuntimeException ignored) {
            // SkyWalking agent not attached
        }
        String inbound = request.getHeaders().getFirst(TRACE_ID_HEADER);
        if (isValidTraceId(inbound)) {
            return inbound.trim();
        }
        return IdUtil.getSnowflakeNextIdStr();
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
