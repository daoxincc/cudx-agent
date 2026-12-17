package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流业务监听器联动目标类型。
 */
public enum WorkflowListenerTargetType {

    /** 平台内部业务微服务（基于 @WorkflowListener 注解自动注册与服务发现直连） */
    SERVICE,

    /** 外部接口集成中心已登记的 REST / SOAP 1.1 / SOAP 1.2 接口 */
    INTEGRATION;

    public static WorkflowListenerTargetType parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return SERVICE;
        }
        try {
            return WorkflowListenerTargetType.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return SERVICE;
        }
    }
}
