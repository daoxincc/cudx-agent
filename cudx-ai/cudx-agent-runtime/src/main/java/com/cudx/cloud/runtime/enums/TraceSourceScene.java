package com.cudx.cloud.runtime.enums;

/**
 * Agent Trace 触发来源场景枚举。
 */
public enum TraceSourceScene {
    /** 对话工作台流式交互 */
    CHAT,
    /** 工作流 AI 节点调用 */
    WORKFLOW,
    /** 系统内部或外部接口同步调用 */
    SYSTEM
}
