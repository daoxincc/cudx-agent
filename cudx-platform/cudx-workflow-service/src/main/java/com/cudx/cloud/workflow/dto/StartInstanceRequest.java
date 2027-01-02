package com.cudx.cloud.workflow.dto;

import com.cudx.cloud.workflow.support.ExactNumberMapDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.Map;
import java.util.UUID;

/**
 * 发起流程实例请求。
 *
 * @param definitionId       流程定义 ID
 * @param title              流程实例标题（选填，留空自动生成）
 * @param bizKey             业务单据号（选填）
 * @param formData           发起表单键值数据
 * @param requestId          跨 Run 幂等请求标识（选填；同一租户下重复提交返回原实例并校验权限与参数摘要）
 * @param frozenDependencies 启动时冻结的外部依赖版本快照（如 bundleId / agentAppVersionId / modelSnapshotId）
 * @param expectedVersion    前端渲染发起表单时对应的流程版本号（选填；首次创建时若与当前生效版本不一致则返回 409 提示刷新）
 */
public record StartInstanceRequest(
        UUID definitionId,
        String title,
        String bizKey,
        @JsonDeserialize(using = ExactNumberMapDeserializer.class)
        Map<String, Object> formData,
        String requestId,
        Map<String, Object> frozenDependencies,
        Integer expectedVersion
) {
    /**
     * 兼容历史 4 参数构造器。
     */
    public StartInstanceRequest(
            UUID definitionId,
            String title,
            String bizKey,
            Map<String, Object> formData
    ) {
        this(definitionId, title, bizKey, formData, null, null, null);
    }

    /**
     * 兼容 5 参数构造器（携带 {@code requestId}，无外部冻结依赖）。
     */
    public StartInstanceRequest(
            UUID definitionId,
            String title,
            String bizKey,
            Map<String, Object> formData,
            String requestId
    ) {
        this(definitionId, title, bizKey, formData, requestId, null, null);
    }

    /**
     * 兼容 6 参数构造器（未指定预期版本号）。
     */
    public StartInstanceRequest(
            UUID definitionId,
            String title,
            String bizKey,
            Map<String, Object> formData,
            String requestId,
            Map<String, Object> frozenDependencies
    ) {
        this(definitionId, title, bizKey, formData, requestId, frozenDependencies, null);
    }
}
