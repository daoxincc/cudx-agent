package com.cudx.cloud.runtime.service;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Agent SSE 流式对话编排与运行任务控制服务接口。
 */
public interface AgentChatService {

    /**
     * 发起流式对话请求参数。
     * <p>
     * 注意：Spring Boot 4.x（Jackson 3）默认开启 FAIL_ON_NULL_FOR_PRIMITIVES，
     * 可选布尔字段需使用包装类型 {@link Boolean}，避免前端缺省传参时触发 400 反序列化失败。
     *
     * @param sessionId        已有会话 ID（为空时自动创建新会话）
     * @param agentAppId       绑定的 Agent 应用 ID（可选）
     * @param message          本轮用户输入消息
     * @param modelId          指定模型定义 ID（可选）
     * @param enableWebSearch  是否开启联网搜索（可选）
     * @param knowledgeBaseIds 关联知识库 ID 列表（可选）
     * @param attachmentDocIds 附件文档 ID 列表（可选）
     * @param mentionedSkills  显式激活的技能名称列表（可选）
     * @param promptKey        Prompt 模板编码（可选）
     * @param promptVariables  Prompt 模板变量（可选）
     */
    record ChatStreamRequest(
            UUID sessionId,
            UUID agentAppId,
            String message,
            UUID modelId,
            Boolean enableWebSearch,
            List<UUID> knowledgeBaseIds,
            List<UUID> attachmentDocIds,
            List<String> mentionedSkills,
            String promptKey,
            Map<String, Object> promptVariables
    ) {}

    /**
     * 主动中止指定 runId 对应的流式生成任务（强校验任务归属，禁止跨用户中止）。
     *
     * @param runId 流式运行 ID
     */
    void cancelRun(String runId);

    /**
     * 发起 SSE 流式对话，异步驱动模型调用、工具执行、思考链推送、持久化与审计上报。
     *
     * @param req 流式对话请求参数
     * @return SSE 事件发射器
     */
    SseEmitter streamChat(ChatStreamRequest req);

    /**
     * 按 {@code runId} 与最后已接收的 {@code lastEventId} 断线重连续传 SSE 事件流。
     *
     * @param runId       流式运行 ID
     * @param lastEventId 客户端最后接收的事件序号（0 表示从头补发）
     * @return 续传 SSE 事件发射器
     */
    SseEmitter reconnectRun(String runId, long lastEventId);
}
