package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流节点类型枚举（统一承载业务审批节点与 AI 编排节点）。
 */
public enum WorkflowNodeType {
    /** 流程开始节点 */
    START,
    /** 流程结束节点 */
    END,
    /** 人工审批节点（单签/会签/或签/依次审批） */
    APPROVAL,
    /** 条件分支网关 */
    CONDITION,
    /** AI 大模型推理节点 */
    AI_LLM,
    /** AI 知识库检索节点（Phase 2） */
    AI_RAG,
    /** AI 技能/工具调用节点（Phase 2） */
    AI_SKILL,
    /** AI 智能体应用执行节点（复用已发布 Agent 应用的提示词、知识库与业务工具） */
    AI_AGENT,
    /** 抄送节点（Phase 2） */
    CC,
    /** 并行分叉/汇聚节点（Phase 2） */
    PARALLEL,
    /** HTTP 外部集成节点（Phase 2） */
    HTTP
}
