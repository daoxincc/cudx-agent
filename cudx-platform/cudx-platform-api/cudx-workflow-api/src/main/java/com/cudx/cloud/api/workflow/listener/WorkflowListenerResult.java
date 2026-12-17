package com.cudx.cloud.api.workflow.listener;

import java.util.Map;

/**
 * 工作流事件监听器执行结果。
 *
 * @param success   是否执行成功（同步 + BLOCK 策略下为 false 时将阻断当前操作并提示 message）
 * @param message   业务提示或失败原因
 * @param variables 可选：回写并合并到流程上下文的变量（供下游条件分支与 AI 节点引用）
 */
public record WorkflowListenerResult(
        boolean success,
        String message,
        Map<String, Object> variables
) {
    /** 快速构建成功结果（无回写变量） */
    public static WorkflowListenerResult ok() {
        return new WorkflowListenerResult(true, "OK", Map.of());
    }

    /** 快速构建带回写变量的成功结果 */
    public static WorkflowListenerResult ok(Map<String, Object> variables) {
        return new WorkflowListenerResult(true, "OK", variables != null ? variables : Map.of());
    }

    /** 快速构建失败/阻断结果 */
    public static WorkflowListenerResult fail(String message) {
        return new WorkflowListenerResult(false, message != null ? message : "业务监听器校验未通过", Map.of());
    }
}
