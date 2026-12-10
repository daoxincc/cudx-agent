package com.cudx.cloud.gateway.filter;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;

/**
 * 真实客户端 IP 解析与透传过滤器：
 * <ol>
 *   <li>优先从反代头 {@code X-Forwarded-For}（取首跳）/ {@code X-Real-IP} 解析，兜底取 TCP 对端地址；</li>
 *   <li>将 IPv6 回环地址（{@code 0:0:0:0:0:0:0:1} / {@code ::1}）规范化为 {@code 127.0.0.1}；</li>
 *   <li>写入 Exchange 属性 {@link #ATTR_CLIENT_IP} 供访问日志、限流等后续过滤器复用，
 *       并统一写入 {@code X-Real-IP} 请求头透传至下游微服务与审计中心。</li>
 * </ol>
 */
@Component
public class ClientIpGlobalFilter implements GlobalFilter, Ordered {

    public static final String HEADER_REAL_IP = "X-Real-IP";
    public static final String HEADER_FORWARDED_FOR = "X-Forwarded-For";
    public static final String ATTR_CLIENT_IP = "cudx.client.ip";

    /**
     * 解析客户端真实 IP，写入 Exchange 属性并透传至下游 {@code X-Real-IP} 请求头。
     *
     * @param exchange 当前请求交换上下文
     * @param chain    网关过滤器链
     * @return 异步完成信号
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String clientIp = resolveClientIp(request);
        exchange.getAttributes().put(ATTR_CLIENT_IP, clientIp);

        ServerHttpRequest mutatedRequest = request.mutate()
                .header(HEADER_REAL_IP, clientIp)
                .build();
        return chain.filter(exchange.mutate().request(mutatedRequest).build());
    }

    /**
     * 按 {@code X-Forwarded-For}、{@code X-Real-IP} 与对端连接地址的优先级解析客户端 IP。
     *
     * @param request 网关入站请求
     * @return 规范化后的客户端 IP，无法获取时返回 {@code "-"}
     */
    private String resolveClientIp(ServerHttpRequest request) {
        String forwardedFor = request.getHeaders().getFirst(HEADER_FORWARDED_FOR);
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            int commaIdx = forwardedFor.indexOf(',');
            String firstHop = (commaIdx > 0 ? forwardedFor.substring(0, commaIdx) : forwardedFor).trim();
            if (!firstHop.isBlank() && !"unknown".equalsIgnoreCase(firstHop)) {
                return normalizeIp(firstHop);
            }
        }
        String realIp = request.getHeaders().getFirst(HEADER_REAL_IP);
        if (realIp != null && !realIp.isBlank() && !"unknown".equalsIgnoreCase(realIp.trim())) {
            return normalizeIp(realIp.trim());
        }
        InetSocketAddress remoteAddress = request.getRemoteAddress();
        if (remoteAddress != null && remoteAddress.getAddress() != null) {
            return normalizeIp(remoteAddress.getAddress().getHostAddress());
        }
        return "-";
    }

    /**
     * 将 IPv6 本地回环地址规范化为 {@code 127.0.0.1}。
     *
     * @param ip 原始 IP 字符串
     * @return 规范化后的 IP 字符串
     */
    private String normalizeIp(String ip) {
        if ("0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip)) {
            return "127.0.0.1";
        }
        return ip;
    }

    /**
     * 返回过滤器执行顺序（位于 TraceId 过滤器之后、访问日志过滤器之前）。
     *
     * @return 过滤器优先级序号
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }
}
