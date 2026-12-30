package com.cudx.cloud.runtime.enums;

/**
 * Agent SSE 流式对话事件类型枚举。
 */
public enum AgentSseEventType {

    /** 服务端请求签收回执事件。 */
    ACK("ack"),

    /** 对话元信息事件（runId、sessionId、messageId、modelName）。 */
    META("meta"),

    /** 思考链阶段进度事件。 */
    THOUGHT_STEP("thought_step"),

    /** 知识库或网页引用来源事件。 */
    CITATION("citation"),

    /** 模型深度思考增量事件。 */
    THINKING("thinking"),

    /** 模型回答正文文本增量事件。 */
    TEXT_DELTA("text_delta"),

    /** 高危写工具触发 HITL 人工审批事件。 */
    TOOL_APPROVAL_REQUIRED("tool_approval_required"),

    /** 流式生成正常完成终态事件。 */
    DONE("done"),

    /** 流式生成被主动中止终态事件。 */
    CANCELLED("cancelled"),

    /** 流式生成发生异常或超时终态事件。 */
    ERROR("error"),

    /** 断线续传缓冲缺失或过期，要求客户端拉取快照恢复终态事件。 */
    RESYNC_REQUIRED("resync_required");

    private final String eventName;

    AgentSseEventType(String eventName) {
        this.eventName = eventName;
    }

    /**
     * 获取对外 SSE 协议使用的小写蛇形事件名称。
     *
     * @return SSE 事件名称
     */
    public String eventName() {
        return eventName;
    }

    /**
     * 判断当前事件是否为流式终态事件。
     *
     * @return 终态事件返回 {@code true}
     */
    public boolean isTerminal() {
        return this == DONE || this == CANCELLED || this == ERROR || this == RESYNC_REQUIRED;
    }

    /**
     * 判断给定 SSE 事件名称字符串是否为终态事件。
     *
     * @param eventName 事件名称
     * @return 终态事件名称返回 {@code true}
     */
    public static boolean isTerminalEventName(String eventName) {
        return DONE.eventName.equals(eventName)
                || CANCELLED.eventName.equals(eventName)
                || ERROR.eventName.equals(eventName)
                || RESYNC_REQUIRED.eventName.equals(eventName);
    }
}
