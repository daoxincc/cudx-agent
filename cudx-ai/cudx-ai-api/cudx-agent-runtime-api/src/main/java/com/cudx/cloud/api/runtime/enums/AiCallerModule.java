package com.cudx.cloud.api.runtime.enums;

/**
 * 统一 AI 执行入口调用方模块标识枚举。
 */
public enum AiCallerModule {

    /** 工作流编排引擎（如 AI_AGENT 节点调用）。 */
    WORKFLOW,

    /** 候选发布包服务端门禁评测执行器。 */
    EVAL_GATE,

    /** 平台内部默认调用方。 */
    INTERNAL
}
