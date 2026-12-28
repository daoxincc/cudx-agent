package com.cudx.cloud.runtime.service;

import com.cudx.cloud.runtime.entity.ChatMessageEntity;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 会话与消息持久化服务接口。
 */
public interface SessionService {

    /**
     * 查询会话列表（按置顶状态与更新时间倒序排列）。
     *
     * @return 会话摘要信息列表
     */
    List<Map<String, Object>> listSessions();

    /**
     * 获取指定会话的累计 Token 消耗统计（强校验当前用户会话归属）。
     *
     * @param sessionId 会话 ID
     * @return 包含 promptTokens、completionTokens、cachedTokens 的统计 Map
     */
    Map<String, Long> getSessionTokenUsage(UUID sessionId);

    /**
     * 内部回调使用的会话累计 Token 消耗查询（用于已校验归属后的异步流式结束回调）。
     *
     * @param sessionId 会话 ID
     * @return 包含 promptTokens、completionTokens、cachedTokens 的统计 Map
     */
    Map<String, Long> getSessionTokenUsageInternal(UUID sessionId);

    /**
     * 校验指定会话是否存在且归属于当前登录用户与租户（越权直接抛出异常）。
     *
     * @param sessionId 会话 ID
     */
    void assertSessionOwned(UUID sessionId);

    /**
     * 创建新的对话会话。
     *
     * @param title             会话标题
     * @param modelDefinitionId 绑定的模型定义 ID（可为 null）
     * @return 新建会话的 ID
     */
    UUID createSession(String title, UUID modelDefinitionId);

    /**
     * 创建绑定指定 Agent 应用的对话会话。
     *
     * @param title             会话标题
     * @param modelDefinitionId 绑定的模型定义 ID（可为 null）
     * @param agentAppId        绑定的 Agent 应用 ID（可为 null）
     * @return 新建会话的 ID
     */
    UUID createSession(String title, UUID modelDefinitionId, UUID agentAppId);

    /**
     * 持久化消息的思考链步骤与引用来源（JSONB），防止刷新后丢失。
     *
     * @param messageId        消息 ID
     * @param thoughtStepsJson 思考链步骤 JSON 数组
     * @param citationsJson    引用来源 JSON 数组
     */
    void saveMessageRichMetadata(UUID messageId, String thoughtStepsJson, String citationsJson);

    /**
     * 读取指定会话的滚动摘要（内部回调使用）。
     *
     * @param sessionId 会话 ID
     * @return 滚动摘要文本（无则返回 null）
     */
    String getRollingSummaryInternal(UUID sessionId);

    /**
     * 更新指定会话的滚动摘要（内部异步任务使用）。
     *
     * @param sessionId  会话 ID
     * @param summary    压缩后的摘要文本
     * @param untilMsgId 覆盖到的最后一条消息 ID
     */
    void updateRollingSummaryInternal(UUID sessionId, String summary, UUID untilMsgId);

    /**
     * 更新指定会话绑定的模型。
     *
     * @param sessionId         会话 ID
     * @param modelDefinitionId 新的模型定义 ID
     */
    void updateSessionModel(UUID sessionId, UUID modelDefinitionId);

    /**
     * 更新指定会话绑定的 Agent 应用（传入 {@code null} 表示解绑并切回通用助手）。
     *
     * @param sessionId  会话 ID
     * @param agentAppId 新的 Agent 应用 ID（可为 null）
     */
    void updateSessionAgentApp(UUID sessionId, UUID agentAppId);

    /**
     * 查询指定会话当前绑定的 Agent 应用 ID（内部回调使用，调用前需已完成会话归属校验）。
     *
     * @param sessionId 会话 ID
     * @return 绑定的 Agent 应用 ID，未绑定时返回 {@code null}
     */
    UUID getSessionAgentAppIdInternal(UUID sessionId);

    /**
     * 重命名指定会话。
     *
     * @param sessionId 会话 ID
     * @param title     新的会话标题
     */
    void renameSession(UUID sessionId, String title);

    /**
     * 更新指定会话的置顶状态。
     *
     * @param sessionId 会话 ID
     * @param pinned    是否置顶
     */
    void updateSessionPin(UUID sessionId, boolean pinned);

    /**
     * 删除指定会话及其关联消息。
     *
     * @param sessionId 会话 ID
     */
    void deleteSession(UUID sessionId);

    /**
     * 查询指定会话的全部历史消息列表。
     *
     * @param sessionId 会话 ID
     * @return 按创建时间升序排列的消息列表
     */
    List<Map<String, Object>> listMessages(UUID sessionId);

    /**
     * 按时间正序获取指定会话最近 N 条已完成的历史消息，用于构造多轮对话上下文。
     *
     * @param sessionId        会话 ID
     * @param excludeMessageId 需要排除的消息 ID（通常为当前刚落盘的用户消息）
     * @param maxMessages      最大返回消息条数
     * @return 历史消息实体列表
     */
    List<ChatMessageEntity> listRecentContextMessages(UUID sessionId, UUID excludeMessageId, int maxMessages);

    /**
     * 保存一条新的对话消息。
     *
     * @param sessionId 所属会话 ID
     * @param role      消息角色（USER / ASSISTANT / TOOL / SYSTEM）
     * @param content   消息正文内容
     * @param status    消息状态（STREAMING / DONE / CANCELLED / ERROR）
     * @return 新建消息的 ID
     */
    UUID saveMessage(UUID sessionId, String role, String content, String status);

    /**
     * 消息更新命令参数。
     *
     * @param messageId       消息 ID
     * @param content         消息正文内容
     * @param thinkingContent 深度思考过程内容
     * @param tokenUsage      本条消息对应的 Token 消耗统计
     * @param status          消息状态
     */
    record MessageUpdateCommand(
            UUID messageId,
            String content,
            String thinkingContent,
            Map<String, Long> tokenUsage,
            String status
    ) {}

    /**
     * 更新消息正文内容与状态。
     *
     * @param messageId 消息 ID
     * @param content   消息正文内容
     * @param status    消息状态
     */
    void updateMessage(UUID messageId, String content, String status);

    /**
     * 更新消息正文内容、深度思考过程与状态。
     *
     * @param messageId       消息 ID
     * @param content         消息正文内容
     * @param thinkingContent 深度思考过程内容
     * @param status          消息状态
     */
    void updateMessage(UUID messageId, String content, String thinkingContent, String status);

    /**
     * 按命令对象完整更新消息内容、思考过程、Token 消耗及状态。
     *
     * @param cmd 消息更新命令
     */
    void updateMessage(MessageUpdateCommand cmd);
}
