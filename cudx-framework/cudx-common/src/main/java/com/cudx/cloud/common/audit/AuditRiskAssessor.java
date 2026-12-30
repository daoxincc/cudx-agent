package com.cudx.cloud.common.audit;

import java.util.Map;

/**
 * Agent 审计风险分级统一门面：
 * 拆分为 {@link PromptRiskAssessor}（Prompt 自然语言意图评估）与 {@link ToolCallRiskAssessor}（Tool/MCP 工具调用与入参评估）双评估入口。
 */
public final class AuditRiskAssessor {

    /** 私有构造器，禁止外部实例化 */
    private AuditRiskAssessor() {
    }

    /**
     * 评估用户输入 / Prompt 的风险等级。
     */
    public static AuditRiskAssessment assessPrompt(String prompt) {
        return PromptRiskAssessor.assess(prompt);
    }

    /**
     * 评估 Tool / MCP 调用（工具名 + 结构化入参 Map）的风险等级。
     */
    public static AuditRiskAssessment assessToolCall(String toolName, Map<String, Object> toolArgs) {
        return ToolCallRiskAssessor.assess(toolName, toolArgs);
    }

    /**
     * 评估 Tool / MCP 调用（工具名 + 原始入参字符串）的风险等级。
     */
    public static AuditRiskAssessment assessToolCall(String toolName, String rawArgs) {
        return ToolCallRiskAssessor.assess(toolName, rawArgs);
    }

    /**
     * 返回两个风险等级中较高的一级。
     */
    public static AuditRiskLevel max(AuditRiskLevel a, AuditRiskLevel b) {
        if (a == null) return b != null ? b : AuditRiskLevel.LOW;
        if (b == null) return a;
        return severityOrder(a) >= severityOrder(b) ? a : b;
    }

    /**
     * 获取风险等级对应的严重度数值（数值越大风险越高）。
     *
     * @param level 风险等级
     * @return 严重度序号（0-4）
     */
    static int severityOrder(AuditRiskLevel level) {
        if (level == null) {
            return 0;
        }
        return switch (level) {
            case LOW -> 1;
            case MEDIUM -> 2;
            case HIGH -> 3;
            case CRITICAL -> 4;
        };
    }
}
