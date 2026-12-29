package com.cudx.cloud.api.workflow.ai;

import java.util.UUID;

/**
 * 流程或 Agent Run 启动时登记 Trace 与生效发布包版本关联请求（Wave 1 G3）。
 *
 * @param tenantId        租户 ID
 * @param traceId         链路 Trace ID
 * @param runId           本次执行 Run ID（可为流程实例 ID）
 * @param bundleId        生效发布包 ID
 * @param agentVersionId  冻结的 Agent 应用版本 ID
 * @param modelSnapshotId 冻结的不可变模型配置快照 ID
 */
public record WorkflowTraceStartRequest(
        String tenantId,
        String traceId,
        String runId,
        UUID bundleId,
        UUID agentVersionId,
        UUID modelSnapshotId
) {
}
