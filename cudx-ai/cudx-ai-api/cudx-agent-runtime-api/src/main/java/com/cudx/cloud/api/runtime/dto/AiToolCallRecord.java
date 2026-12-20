package com.cudx.cloud.api.runtime.dto;

/**
 * AI 推理过程中触发的单次工具调用摘要记录。
 *
 * @param toolName   工具名称（如业务接口编码、检索工具名）
 * @param success    是否调用成功
 * @param durationMs 调用耗时（毫秒）
 * @param summary    结果或错误摘要
 */
public record AiToolCallRecord(
        String toolName,
        boolean success,
        long durationMs,
        String summary
) {}
