package com.cudx.cloud.api.integration.dto;

import java.util.Map;

/**
 * 内部微服务调用外部接口的统一请求契约。
 *
 * @param tenantId     租户 ID
 * @param endpointCode 外部接口编码（唯一）
 * @param callerModule 调用来源模块（如 WORKFLOW / JOB / AGENT / DEBUG）
 * @param callerRefId  关联业务引用 ID（如流程实例 ID、任务 ID）
 * @param params       业务参数（用于路径、Query、Header、Body/XML 模板变量插值）
 * @param extraHeaders 本次调用附加请求头（可选）
 */
public record IntegrationInvokeRequest(
        String tenantId,
        String endpointCode,
        String callerModule,
        String callerRefId,
        Map<String, Object> params,
        Map<String, String> extraHeaders
) {}
