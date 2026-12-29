package com.cudx.cloud.api.workflow.ai;

import java.util.UUID;

/**
 * 受控外部动作确认生效后补写 Trace 外部回执关联请求（Wave 1 G3）。
 *
 * @param tenantId          租户 ID
 * @param traceId           链路 Trace ID
 * @param actionId          稳定受控动作 ID
 * @param externalReceiptId 外部系统确认回执号
 */
public record WorkflowTraceReceiptPatchRequest(
        String tenantId,
        String traceId,
        UUID actionId,
        String externalReceiptId
) {
}
