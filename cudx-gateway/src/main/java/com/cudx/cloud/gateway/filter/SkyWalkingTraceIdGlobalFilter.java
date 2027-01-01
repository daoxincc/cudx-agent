package com.cudx.cloud.gateway.filter;

import cn.hutool.core.util.IdUtil;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import lombok.extern.slf4j.Slf4j;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.slf4j.MDC;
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
@Slf4j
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

    /**
     * 生成或复用全链路 TraceId，并同步写入 Exchange 属性、下游请求头及 HTTP 响应头。
     *
     * @param exchange 当前请求交换上下文
     * @param chain    网关过滤器链
     * @return 异步完成信号
     */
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

    /**
     * 按 SkyWalking 上下文、入站 {@code X-Trace-Id} 请求头、雪花算法生成的优先级解析 TraceId。
     *
     * @param request 网关入站请求
     * @return 有效的全链路 TraceId
     */
    private String resolveTraceId(ServerHttpRequest request) {
        try {
            String swTraceId = TraceContext.traceId();
            if (isValidTraceId(swTraceId)) {
                return swTraceId;
            }
        } catch (LinkageError | RuntimeException ex) {
            log.debug("SkyWalking TraceContext 不可用，回退至请求头或雪花算法生成 TraceId：{}", ex.getMessage());
        }
        String inbound = request.getHeaders().getFirst(TRACE_ID_HEADER);
        if (isValidTraceId(inbound)) {
            return inbound.trim();
        }
        return IdUtil.getSnowflakeNextIdStr();
    }

    /**
     * 校验 TraceId 是否为非空且非占位符的有效值。
     *
     * @param traceId 待校验的 TraceId
     * @return 有效返回 {@code true}，否则返回 {@code false}
     */
    private boolean isValidTraceId(String traceId) {
        return traceId != null
                && !traceId.isBlank()
                && !"N/A".equalsIgnoreCase(traceId)
                && !"Ignored_Trace".equalsIgnoreCase(traceId);
    }

    /**
     * 返回过滤器最高执行优先级，确保后续所有过滤器均可读取 TraceId。
     *
     * @return 过滤器优先级序号
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * 仅在同步写日志时使用请求链路标识，结束后恢复调用方上下文。
     *
     * @param traceId 请求链路标识
     * @param action 日志写入操作
     */
    public static void logWithTrace(String traceId, Runnable action) {
        if (traceId == null || traceId.isBlank()) {
            action.run();
            return;
        }
        String key = CudxTraceIdConverter.MDC_TRACE_ID_KEY;
        String previous = MDC.get(key);
        MDC.put(key, traceId);
        try {
            action.run();
        } finally {
            if (previous == null) {
                MDC.remove(key);
            } else {
                MDC.put(key, previous);
            }
        }
    }
}
