package com.cudx.cloud.common.audit;

/**
 * 审计风险评估来源枚举。
 */
public enum AuditRiskSource {

    /** 用户输入或自然语言提示词（Prompt）风险评估。 */
    PROMPT,

    /** Tool / MCP 工具调用风险评估。 */
    TOOL_CALL
}
