package com.cudx.cloud.common.audit;

/**
 * 审计风险评估结果（统一承载 Prompt 评估与 ToolCall 评估的输出）。
 *
 * @param level         风险等级（LOW / MEDIUM / HIGH / CRITICAL）
 * @param guardrailType 命中的安全规则/护栏类别（低危无命中时可为空）
 * @param detail        风险判定原因说明
 * @param source        评估来源（PROMPT / TOOL_CALL）
 */
public record AuditRiskAssessment(
        AuditRiskLevel level,
        String guardrailType,
        String detail,
        String source
) {
    public static final String SOURCE_PROMPT = "PROMPT";
    public static final String SOURCE_TOOL_CALL = "TOOL_CALL";

    public static AuditRiskAssessment low(String source) {
        return new AuditRiskAssessment(AuditRiskLevel.LOW, null, null, source);
    }

    public static AuditRiskAssessment of(AuditRiskLevel level, String guardrailType, String detail, String source) {
        return new AuditRiskAssessment(level != null ? level : AuditRiskLevel.LOW, guardrailType, detail, source);
    }

    public boolean isHighOrCritical() {
        return level == AuditRiskLevel.HIGH || level == AuditRiskLevel.CRITICAL;
    }
}
