package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.runtime.service.AgentChatService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Agent SSE 流式对话与运行控制 REST 控制器。
 * <p>
 * 提供 SSE 流式对话（对齐前端 vue-element-plus-x 事件协议）以及运行中任务主动中止。
 */
@Tag(name = "智能体对话", description = "SSE 流式对话与运行任务控制")
@RequirePermission("menu:chat")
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

    /**
     * 按 {@code runId} 与 {@code Last-Event-ID} 断线重连续传 SSE 流（自动补发断线期间遗漏的事件）。
     *
     * @param runId          流式运行 ID
     * @param lastEventIdHdr HTTP {@code Last-Event-ID} 请求头（优先）
     * @param lastEventIdQry 查询参数 {@code lastEventId}（兜底）
     * @return 续传 SSE 事件发射器
     */
    @Operation(summary = "断线重连续传 SSE 对话流")
    @GetMapping(value = "/{runId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter reconnectRun(
            @PathVariable("runId") String runId,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventIdHdr,
            @RequestParam(value = "lastEventId", required = false) Long lastEventIdQry
    ) {
        long lastSeq = 0L;
        if (lastEventIdHdr != null && !lastEventIdHdr.isBlank()) {
            try {
                lastSeq = Long.parseLong(lastEventIdHdr.trim());
            } catch (NumberFormatException ex) {
                lastSeq = lastEventIdQry != null ? lastEventIdQry : 0L;
            }
        } else if (lastEventIdQry != null) {
            lastSeq = lastEventIdQry;
        }
        return agentChatService.reconnectRun(runId, Math.max(0L, lastSeq));
    }
}
