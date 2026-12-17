package com.cudx.cloud.workflow.engine;

import java.util.Map;

/**
 * 节点执行器的标准返回结果，驱动引擎决定继续推进、挂起等待人工还是结束流程。
 *
 * @param action       流转指令（CONTINUE / WAIT_HUMAN / COMPLETE_WORKFLOW）
 * @param branchHandle 分支句柄（仅 CONDITION 节点使用）
 * @param output       节点输出数据（写入轨迹与全局上下文）
 * @param tokenUsage   AI 节点 Token 消耗统计（非 AI 节点为空 Map）
 */
public record NodeExecutionResult(
        Action action,
        String branchHandle,
        Map<String, Object> output,
        Map<String, Object> tokenUsage
) {
    /**
     * 引擎流转指令枚举。
     */
    public enum Action {
        /** 自动推进至下游后继节点 */
        CONTINUE,
        /** 挂起等待人工审批任务完成 */
        WAIT_HUMAN,
        /** 并行汇聚网关暂未收齐上游分支，静默等待其他分支到达 */
        WAIT_JOIN,
        /** 结束当前流程实例并标记为 COMPLETED */
        COMPLETE_WORKFLOW
    }

    public static NodeExecutionResult continueWith(Map<String, Object> output) {
        return new NodeExecutionResult(Action.CONTINUE, null, output != null ? output : Map.of(), Map.of());
    }

    public static NodeExecutionResult continueWith(Map<String, Object> output, Map<String, Object> tokenUsage) {
        return new NodeExecutionResult(
                Action.CONTINUE,
                null,
                output != null ? output : Map.of(),
                tokenUsage != null ? tokenUsage : Map.of()
        );
    }

    public static NodeExecutionResult continueBranch(String branchHandle, Map<String, Object> output) {
        return new NodeExecutionResult(Action.CONTINUE, branchHandle, output != null ? output : Map.of(), Map.of());
    }

    public static NodeExecutionResult waitHuman(Map<String, Object> output) {
        return new NodeExecutionResult(Action.WAIT_HUMAN, null, output != null ? output : Map.of(), Map.of());
    }

    public static NodeExecutionResult waitJoin(Map<String, Object> output) {
        return new NodeExecutionResult(Action.WAIT_JOIN, null, output != null ? output : Map.of(), Map.of());
    }

    public static NodeExecutionResult completeWorkflow(Map<String, Object> output) {
        return new NodeExecutionResult(Action.COMPLETE_WORKFLOW, null, output != null ? output : Map.of(), Map.of());
    }
}
