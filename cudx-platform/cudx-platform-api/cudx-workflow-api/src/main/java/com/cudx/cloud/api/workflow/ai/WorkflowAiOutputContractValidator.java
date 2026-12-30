package com.cudx.cloud.api.workflow.ai;

import java.util.Collection;
import java.util.Map;

/**
 * 工作流 AI 节点结构化输出契约单源校验器（SSOT）。
 * <p>
 * 由生产节点执行器 {@code AiAgentNodeExecutor} 与发布门禁评测执行器 {@code RuntimeSnapshotEvalCaseExecutor}
 * 共同复用，彻底消除评测与生产对 JSON 结构化输出及 {@code requiredFields} 校验规则的双轨漂移。
 */
public final class WorkflowAiOutputContractValidator {

    /** 私有构造器，禁止外部实例化 */
    private WorkflowAiOutputContractValidator() {
    }

    /**
     * 校验 AI 节点结构化输出是否满足生产契约。
     *
     * @param outputJson     是否要求输出合法 JSON 对象
     * @param structuredData 已解析的结构化 JSON 字段映射
     * @param requiredFields 必需字段列表（可为空）
     * @return 校验结果（通过或携带明确失败原因）
     */
    public static ValidationResult validate(
            boolean outputJson,
            Map<String, Object> structuredData,
            Collection<?> requiredFields
    ) {
        if (!outputJson) {
            return ValidationResult.pass();
        }
        if (structuredData == null || structuredData.isEmpty()) {
            return ValidationResult.fail("AI 节点未返回有效的结构化 JSON 结果");
        }
        if (requiredFields != null) {
            for (Object rawField : requiredFields) {
                if (rawField == null) {
                    continue;
                }
                String field = String.valueOf(rawField).trim();
                if (field.isEmpty()) {
                    continue;
                }
                if (!structuredData.containsKey(field)) {
                    return ValidationResult.fail("AI 节点结构化结果缺少必需字段: " + field);
                }
                Object value = structuredData.get(field);
                if (value == null || (value instanceof String s && s.isBlank())) {
                    return ValidationResult.fail("AI 节点结构化结果必需字段为空: " + field);
                }
            }
        }
        return ValidationResult.pass();
    }

    /**
     * 契约校验结果值对象。
     *
     * @param valid   是否通过校验
     * @param message 失败原因（通过时为空字符串）
     */
    public record ValidationResult(boolean valid, String message) {

        /**
         * 构造校验通过结果。
         *
         * @return 通过结果
         */
        public static ValidationResult pass() {
            return new ValidationResult(true, "");
        }

        /**
         * 构造校验失败结果。
         *
         * @param message 失败原因说明
         * @return 失败结果
         */
        public static ValidationResult fail(String message) {
            return new ValidationResult(false, message != null ? message : "AI 节点输出契约校验失败");
        }
    }
}
