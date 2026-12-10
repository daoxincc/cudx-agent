package com.cudx.cloud.runtime.service;

import com.cudx.cloud.runtime.entity.ChatMessageEntity;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 会话与消息持久化服务接口。
 */
public interface SessionService {

    List<Map<String, Object>> listSessions();

    Map<String, Long> getSessionTokenUsage(UUID sessionId);

    UUID createSession(String title, UUID modelDefinitionId);

    void updateSessionModel(UUID sessionId, UUID modelDefinitionId);

    void renameSession(UUID sessionId, String title);

    void updateSessionPin(UUID sessionId, boolean pinned);

    void deleteSession(UUID sessionId);

    List<Map<String, Object>> listMessages(UUID sessionId);

    /**
     * 按时间正序获取指定会话最近 N 条已完成的历史消息，用于构造多轮对话上下文。
     */
    List<ChatMessageEntity> listRecentContextMessages(UUID sessionId, UUID excludeMessageId, int maxMessages);

    UUID saveMessage(UUID sessionId, String role, String content, String status);

    void updateMessage(UUID messageId, String content, String status);

    void updateMessage(UUID messageId, String content, String thinkingContent, String status);

    void updateMessage(UUID messageId, String content, String thinkingContent,
                       Map<String, Long> tokenUsage, String status);
}
