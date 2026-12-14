package com.cudx.cloud.common.dto;

import java.util.Map;

/**
 * 标准 SSE 流式事件载荷，与前端 vue-element-plus-x（BubbleList + ThoughtChain）事件协议对齐。
 *
 * @param event 事件名称（如 meta / thought_step / text_delta / citation / done / error）
 * @param data  事件 JSON 数据体
 */
public record SseEventPayload(
        String event,
        Map<String, Object> data
) {
    /**
     * 快速构造 SSE 事件载荷。
     */
    public static SseEventPayload of(String event, Map<String, Object> data) {
        return new SseEventPayload(event, data);
    }
}
