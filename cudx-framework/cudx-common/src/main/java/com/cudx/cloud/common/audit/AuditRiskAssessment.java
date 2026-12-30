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
    public static final String SOURCE_PROMPT = AuditRiskSource.PROMPT.name();
    public static final String SOURCE_TOOL_CALL = AuditRiskSource.TOOL_CALL.name();

    /**
     * 构造低风险评估结果。
     *
     * @param source 评估来源（PROMPT / TOOL_CALL）
     * @return 低风险评估结果
     */
    public static AuditRiskAssessment low(String source) {
        return new AuditRiskAssessment(AuditRiskLevel.LOW, null, null, source);
    }

    /**
     * 构造低风险评估结果。
     *
     * @param source 评估来源枚举
     * @return 低风险评估结果
     */
    public static AuditRiskAssessment low(AuditRiskSource source) {
        return low(source != null ? source.name() : null);
    }

    /**
     * 构造指定等级的风险评估结果。
     *
     * @param level         风险等级，为 {@code null} 时默认 {@link AuditRiskLevel#LOW}
     * @param guardrailType 命中的安全护栏类型
     * @param detail        风险判定原因说明
     * @param source        评估来源
     * @return 风险评估结果
     */
    public static AuditRiskAssessment of(AuditRiskLevel level, String guardrailType, String detail, String source) {
        return new AuditRiskAssessment(level != null ? level : AuditRiskLevel.LOW, guardrailType, detail, source);
    }

    /**
     * 构造指定等级的风险评估结果。
     *
     * @param level         风险等级，为 {@code null} 时默认 {@link AuditRiskLevel#LOW}
     * @param guardrailType 命中的安全护栏类型枚举（可为 {@code null}）
     * @param detail        风险判定原因说明
     * @param source        评估来源枚举
     * @return 风险评估结果
     */
    public static AuditRiskAssessment of(
            AuditRiskLevel level,
            AuditGuardrailType guardrailType,
            String detail,
            AuditRiskSource source
    ) {
        return of(
                level,
                guardrailType != null ? guardrailType.name() : null,
                detail,
                source != null ? source.name() : null
        );
    }

    /**
     * 判断当前评估结果是否属于高危或极高危级别。
     *
     * @return 为 HIGH 或 CRITICAL 时返回 {@code true}，否则返回 {@code false}
     */
    public boolean isHighOrCritical() {
        return level == AuditRiskLevel.HIGH || level == AuditRiskLevel.CRITICAL;
    }
}
