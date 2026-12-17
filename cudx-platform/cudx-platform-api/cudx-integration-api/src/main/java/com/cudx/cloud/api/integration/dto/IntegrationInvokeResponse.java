package com.cudx.cloud.api.integration.dto;

import com.cudx.cloud.api.integration.enums.IntegrationProtocol;

import java.util.Map;
import java.util.UUID;

/**
 * 内部微服务调用外部接口的统一响应契约。
 *
 * @param logId         本次调用审计日志 ID
 * @param success       是否调用并满足业务成功判定
 * @param statusCode    HTTP 状态码（未收到响应时为 0）
 * @param protocol      实际执行协议（REST / SOAP_1_1 / SOAP_1_2）
 * @param durationMs    调用耗时（毫秒）
 * @param rawBody       响应原始报文（JSON 或 XML）
 * @param extractedData 解析/提取后的结构化结果数据（供下游变量回写与条件判断）
 * @param errorMessage  失败原因描述（成功时为空）
 */
public record IntegrationInvokeResponse(
        UUID logId,
        boolean success,
        int statusCode,
        IntegrationProtocol protocol,
        long durationMs,
        String rawBody,
        Map<String, Object> extractedData,
        String errorMessage
) {}
