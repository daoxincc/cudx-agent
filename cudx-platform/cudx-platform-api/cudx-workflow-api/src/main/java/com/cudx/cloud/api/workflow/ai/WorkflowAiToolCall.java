package com.cudx.cloud.api.workflow.ai;

/**
 * 工作流 AI 节点最小工具调用摘要 DTO。
 *
 * @param toolName   工具名称
 * @param success    是否调用成功
 * @param durationMs 调用耗时（毫秒）
 * @param summary    结果或错误摘要
 */
public record WorkflowAiToolCall(
        String toolName,
        boolean success,
        long durationMs,
        String summary
) {
}
