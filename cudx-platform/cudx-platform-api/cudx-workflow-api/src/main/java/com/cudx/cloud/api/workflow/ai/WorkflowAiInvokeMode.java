package com.cudx.cloud.api.workflow.ai;

/**
 * 工作流 AI 节点调用模式枚举。
 * <p>
 * 归属平台工作流契约层（{@code cudx-workflow-api}），用于消除平台域对 AI 域 API 的反向依赖。
 */
public enum WorkflowAiInvokeMode {

    /** 按 Prompt 模板编码或不可变版本 ID 执行 */
    PROMPT,

    /** 按已发布 Agent 应用 ID 或编码执行 */
    AGENT_APP,

    /** 按动态技能名称执行 */
    SKILL,

    /** 直接使用自定义提示词与模型参数执行 */
    DIRECT;

    /**
     * 安全解析模式字符串，非法或空值时默认回退为 {@link #DIRECT}。
     *
     * @param raw 原始模式文本
     * @return 解析后的枚举值
     */
    public static WorkflowAiInvokeMode parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return DIRECT;
        }
        try {
            return WorkflowAiInvokeMode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return DIRECT;
        }
    }
}
