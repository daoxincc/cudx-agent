package com.cudx.cloud.runtime.enums;

/**
 * Agent 全链路可观测性标准化 Span 类型枚举。
 */
public enum TraceSpanType {
    /** 用户输入受理与预处理 */
    USER_INPUT,
    /** 大模型推理调用（流式或同步） */
    LLM_CALL,
    /** 知识库与附件 Hybrid RAG 检索 */
    RAG_RETRIEVAL,
    /** 外部业务接口、联网或技能工具调用 */
    TOOL_CALL,
    /** 高危操作人工审批挂起与决策 */
    HITL_APPROVAL,
    /** 长期语义记忆与会话摘要召回 */
    MEMORY_RECALL,
    /** 安全护栏检测与越权拦截 */
    GUARDRAIL,
    /** 多 Agent 协作子智能体调用 */
    SUB_AGENT,
    /** 最终响应收敛与交付 */
    FINAL_RESPONSE
}
