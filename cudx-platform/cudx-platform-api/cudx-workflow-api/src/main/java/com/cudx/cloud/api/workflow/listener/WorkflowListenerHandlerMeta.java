package com.cudx.cloud.api.workflow.listener;

/**
 * 业务微服务已注册的工作流监听器元数据（供流程设计器下拉选择）。
 *
 * @param code        监听器编码
 * @param name        监听器名称
 * @param description 说明
 */
public record WorkflowListenerHandlerMeta(
        String code,
        String name,
        String description
) {}
