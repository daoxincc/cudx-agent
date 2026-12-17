package com.cudx.cloud.integration.engine;

import java.util.Map;

/**
 * 多协议出站执行结果。
 *
 * @param success        是否满足协议与业务成功判定
 * @param statusCode     HTTP 状态码（网络异常时为 0）
 * @param requestUrl     实际请求的完整 URL
 * @param httpMethod     实际使用的 HTTP 方法
 * @param requestHeaders 实际发出的请求头（落库前需脱敏）
 * @param requestBody    实际发出的请求体
 * @param responseBody   原始响应报文
 * @param extractedData  提取后的结构化结果 Map
 * @param errorMessage   失败原因（成功为空串）
 * @param durationMs     耗时（毫秒）
 */
public record ProtocolExecutionResult(
        boolean success,
        int statusCode,
        String requestUrl,
        String httpMethod,
        Map<String, String> requestHeaders,
        String requestBody,
        String responseBody,
        Map<String, Object> extractedData,
        String errorMessage,
        long durationMs
) {}
