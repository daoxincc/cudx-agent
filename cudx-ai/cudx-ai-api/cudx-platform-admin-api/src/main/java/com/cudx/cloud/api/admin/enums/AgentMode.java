package com.cudx.cloud.api.admin.enums;

/**
 * Agent 应用执行模式枚举。
 */
public enum AgentMode {
    /** 声明式 ReAct 对话与工具循环模式 */
    REACT,
    /** 可视化状态图编排模式 */
    GRAPH,
    /** 多 Agent 协同编排模式 */
    MULTI_AGENT;

    /**
     * 安全解析执行模式，空或未知值默认返回 {@link #REACT}。
     *
     * @param raw 原始字符串
     * @return 解析后的枚举值
     */
    public static AgentMode parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return REACT;
        }
        try {
            return AgentMode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return REACT;
        }
    }
}
