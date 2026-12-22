package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.runtime.service.AgentChatService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Agent SSE 流式对话与运行控制 REST 控制器。
 * <p>
 * 提供 SSE 流式对话（对齐前端 vue-element-plus-x 事件协议）以及运行中任务主动中止。
 */
@Tag(name = "智能体对话", description = "SSE 流式对话与运行任务控制")
@RestController
@RequestMapping("/chat")
public class AgentChatController {

    private final AgentChatService agentChatService;

    /**
     * 构造 Agent 对话与运行控制控制器。
     *
     * @param agentChatService Agent 流式对话编排服务
     */
    public AgentChatController(AgentChatService agentChatService) {
        this.agentChatService = agentChatService;
    }

    /**
     * 主动中止指定 runId 对应的流式生成任务（强校验任务归属，禁止跨用户中止）。
     *
     * @param runId 流式运行 ID
     * @return 空结果响应
     */
    @Operation(summary = "中止流式对话任务")
    @PostMapping("/{runId}/cancel")
    public R<Void> cancelRun(@PathVariable("runId") String runId) {
        agentChatService.cancelRun(runId);
        return R.ok();
    }

    /**
     * 发起 SSE 流式对话。
     * <p>
     * 依次推送 {@code ack} -> {@code meta} -> {@code thought_step} -> {@code text_delta} -> {@code done/error} 事件。
     *
     * @param req 流式对话请求体
     * @return SSE 事件发射器
     */
    @Operation(summary = "发起 SSE 流式对话")
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(@RequestBody AgentChatService.ChatStreamRequest req) {
        return agentChatService.streamChat(req);
    }
}
