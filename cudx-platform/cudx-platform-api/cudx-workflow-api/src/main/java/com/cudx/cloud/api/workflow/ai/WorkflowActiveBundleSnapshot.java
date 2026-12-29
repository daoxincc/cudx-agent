package com.cudx.cloud.api.workflow.ai;

import java.util.UUID;

/**
 * 试点当前唯一生效发布包快照（平台侧最小内部契约，避免 {@code cudx-platform} 反向依赖 {@code cudx-ai-api}）。
 *
 * @param bundleId             生效发布包 ID
 * @param pilotCode            试点编码
 * @param bundleVersion        发布包版本号
 * @param agentAppId           绑定的 Agent 应用 ID
 * @param agentAppVersionId    冻结的 Agent 应用版本 ID
 * @param workflowDefinitionId 绑定的流程定义 ID
 * @param workflowVersion      冻结的流程定义版本号
 * @param modelDefinitionId    绑定的模型定义 ID
 * @param modelSnapshotId      冻结的不可变模型配置快照 ID
 * @param bundleFingerprint    发布包完整指纹
 */
public record WorkflowActiveBundleSnapshot(
        UUID bundleId,
        String pilotCode,
        Integer bundleVersion,
        UUID agentAppId,
        UUID agentAppVersionId,
        UUID workflowDefinitionId,
        Integer workflowVersion,
        UUID modelDefinitionId,
        UUID modelSnapshotId,
        String bundleFingerprint
) {
}
