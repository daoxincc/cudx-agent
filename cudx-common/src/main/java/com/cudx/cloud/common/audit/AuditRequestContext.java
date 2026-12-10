package com.cudx.cloud.common.audit;

/**
 * 当前 HTTP 请求的审计上下文（链路 ID、客户端 IP、请求路径与会话 ID）。
 */
public record AuditRequestContext(
        String traceId,
        String clientIp,
        String requestUri,
        String sessionId
) {}
