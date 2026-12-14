package com.cudx.cloud.runtime.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.entity.ChatSessionEntity;
import com.cudx.cloud.runtime.mapper.ChatMessageMapper;
import com.cudx.cloud.runtime.mapper.ChatSessionMapper;
import com.cudx.cloud.runtime.service.SessionService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 会话与消息流水持久化服务。
 * <p>
 * 读写 PostgreSQL {@code agent_runtime} Schema，维护会话列表（含置顶、重命名、模型绑定与删除）
 * 以及全量原始消息流水（用于前端历史展示、审计与后续短期记忆摘要压缩）。
 */
@Service
public class SessionServiceImpl implements SessionService {

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;

    /**
     * 构造会话与消息流水持久化服务。
     *
     * @param sessionMapper 会话 Mapper
     * @param messageMapper 消息 Mapper
     */
    public SessionServiceImpl(ChatSessionMapper sessionMapper,
                              ChatMessageMapper messageMapper) {
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
    }

    /**
     * 查询最近更新的 50 条会话列表（置顶会话优先按置顶时间倒序，其余按最近活跃时间倒序），
     * 同时聚合每个会话累计消耗的输入、输出与缓存 Token 数量。
     */
    @Override
    public List<Map<String, Object>> listSessions() {
        List<Map<String, Object>> rows = sessionMapper.selectRecentSessionsWithUsage();
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            return rows;
        }
        UUID activeOrg = ctx.activeOrgUuid();
        return rows.stream().filter(row -> {
            String rowUser = row.get("user_id") != null ? row.get("user_id").toString() : null;
            boolean userMatch = rowUser == null || "default_user".equals(rowUser) || ctx.userId().equals(rowUser);
            if (!userMatch) {
                return false;
            }
            if (activeOrg == null) {
                return true;
            }
            Object rawOrg = row.get("org_id");
            UUID rowOrg = rawOrg instanceof UUID u ? u : (rawOrg != null ? UUID.fromString(rawOrg.toString()) : null);
            return rowOrg == null || activeOrg.equals(rowOrg);
        }).toList();
    }

    /**
     * 聚合查询指定会话累计消耗的输入、输出与缓存 Token 统计。
     *
     * @param sessionId 会话 ID
     * @return 包含 {@code promptTokens}、{@code completionTokens}、{@code cachedTokens} 的统计映射
     */
    @Override
    public Map<String, Long> getSessionTokenUsage(UUID sessionId) {
        Map<String, Object> row = messageMapper.selectSessionTokenUsage(sessionId);
        if (row == null) {
            return Map.of("promptTokens", 0L, "completionTokens", 0L, "cachedTokens", 0L);
        }
        return Map.of(
                "promptTokens", ((Number) row.get("prompt_tokens")).longValue(),
                "completionTokens", ((Number) row.get("completion_tokens")).longValue(),
                "cachedTokens", ((Number) row.get("cached_tokens")).longValue()
        );
    }

    /**
     * 创建新会话。
     *
     * @param title             会话标题（为空时默认为“新对话”）
     * @param modelDefinitionId 默认绑定的模型 ID（可为空）
     * @return 新建会话 ID
     */
    public UUID createSession(String title, UUID modelDefinitionId) {
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        UserContext ctx = UserContextHolder.get();
        ChatSessionEntity entity = new ChatSessionEntity();
        entity.setId(id);
        entity.setTenantId(ctx != null && ctx.tenantId() != null ? ctx.tenantId() : "default");
        entity.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        entity.setUserId(ctx != null && ctx.isAuthenticated() ? ctx.userId() : "default_user");
        entity.setTitle((title == null || title.isBlank()) ? "新对话" : title);
        entity.setModelDefinitionId(modelDefinitionId);
        entity.setWebSearchEnabled(false);
        entity.setPinned(false);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        sessionMapper.insert(entity);
        return id;
    }

    /**
     * 更新指定会话绑定的模型定义 ID，支持会话中途切换模型并在切回会话时自动恢复。
     *
     * @param sessionId         会话 ID
     * @param modelDefinitionId 新绑定的模型定义 ID
     */
    public void updateSessionModel(UUID sessionId, UUID modelDefinitionId) {
        sessionMapper.update(null, new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .set(ChatSessionEntity::getModelDefinitionId, modelDefinitionId)
                .set(ChatSessionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 重命名指定会话。
     *
     * @param sessionId 会话 ID
     * @param title     新会话标题（自动去除首尾空白并截断至 256 字符）
     */
    public void renameSession(UUID sessionId, String title) {
        String normalized = (title == null || title.isBlank()) ? "新对话" : title.trim();
        if (normalized.length() > 256) {
            normalized = normalized.substring(0, 256);
        }
        sessionMapper.update(null, new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .set(ChatSessionEntity::getTitle, normalized)
                .set(ChatSessionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 更新指定会话的置顶状态。
     *
     * @param sessionId 会话 ID
     * @param pinned    true 表示置顶并记录置顶时间，false 表示取消置顶
     */
    public void updateSessionPin(UUID sessionId, boolean pinned) {
        sessionMapper.update(null, new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .set(ChatSessionEntity::getPinned, pinned)
                .set(ChatSessionEntity::getPinnedAt, pinned ? OffsetDateTime.now() : null));
    }

    /**
     * 删除会话，并在应用层事务内级联清理关联的消息流水。
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteSession(UUID sessionId) {
        messageMapper.delete(new LambdaQueryWrapper<ChatMessageEntity>()
                .eq(ChatMessageEntity::getSessionId, sessionId));
        sessionMapper.deleteById(sessionId);
    }

    /**
     * 按时间正序查询指定会话的全部历史消息。
     */
    @Override
    public List<Map<String, Object>> listMessages(UUID sessionId) {
        return messageMapper.selectMessagesBySessionId(sessionId);
    }

    /**
     * 按时间正序获取指定会话最近 N 条已完成的历史消息，用于构造多轮对话上下文。
     *
     * @param sessionId        会话 ID
     * @param excludeMessageId 需要排除的消息 ID（可为 null）
     * @param maxMessages      最大返回消息条数
     * @return 历史消息实体列表
     */
    @Override
    public List<ChatMessageEntity> listRecentContextMessages(UUID sessionId, UUID excludeMessageId, int maxMessages) {
        if (sessionId == null || maxMessages <= 0) {
            return List.of();
        }
        LambdaQueryWrapper<ChatMessageEntity> query = new LambdaQueryWrapper<ChatMessageEntity>()
                .eq(ChatMessageEntity::getSessionId, sessionId)
                .eq(ChatMessageEntity::getStatus, "DONE")
                .in(ChatMessageEntity::getRole, List.of("USER", "ASSISTANT"))
                .orderByDesc(ChatMessageEntity::getCreatedAt);
        if (excludeMessageId != null) {
            query.ne(ChatMessageEntity::getId, excludeMessageId);
        }
        List<ChatMessageEntity> descList = messageMapper.selectPage(new Page<>(1, maxMessages, false), query).getRecords();
        if (descList == null || descList.isEmpty()) {
            return List.of();
        }
        List<ChatMessageEntity> ascList = new ArrayList<>(descList);
        Collections.reverse(ascList);
        return ascList;
    }

    /**
     * 写入一条消息并刷新所属会话的最近活跃时间。
     *
     * @param sessionId 会话 ID
     * @param role      消息角色（USER / ASSISTANT / TOOL / SYSTEM）
     * @param content   消息正文
     * @param status    消息状态（STREAMING / DONE / CANCELLED / ERROR）
     * @return 新建消息 ID
     */
    public UUID saveMessage(UUID sessionId, String role, String content, String status) {
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        ChatMessageEntity entity = new ChatMessageEntity();
        entity.setId(id);
        entity.setSessionId(sessionId);
        entity.setRole(role);
        entity.setContent(content != null ? content : "");
        entity.setStatus(status);
        entity.setCreatedAt(now);
        messageMapper.insert(entity);

        sessionMapper.update(null, new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .set(ChatSessionEntity::getUpdatedAt, now));
        return id;
    }

    /**
     * 更新流式消息的最终正文与状态。
     */
    public void updateMessage(UUID messageId, String content, String status) {
        updateMessage(messageId, content, null, status);
    }

    /**
     * 更新流式消息的最终正文、思考过程与状态。
     */
    @Override
    public void updateMessage(UUID messageId, String content, String thinkingContent, String status) {
        updateMessage(new MessageUpdateCommand(messageId, content, thinkingContent, null, status));
    }

    /**
     * 更新流式消息的最终正文、思考过程、Token 消耗与状态。
     */
    @Override
    public void updateMessage(MessageUpdateCommand cmd) {
        String normalizedThinking = (cmd.thinkingContent() == null || cmd.thinkingContent().isBlank()) ? null : cmd.thinkingContent();
        messageMapper.update(null, new LambdaUpdateWrapper<ChatMessageEntity>()
                .eq(ChatMessageEntity::getId, cmd.messageId())
                .set(ChatMessageEntity::getContent, cmd.content())
                .set(ChatMessageEntity::getThinkingContent, normalizedThinking)
                .set(ChatMessageEntity::getStatus, cmd.status()));

        Map<String, Long> tokenUsage = cmd.tokenUsage();
        if (tokenUsage != null && !tokenUsage.isEmpty()) {
            long prompt = tokenUsage.getOrDefault("promptTokens", 0L);
            long completion = tokenUsage.getOrDefault("completionTokens", 0L);
            long cached = tokenUsage.getOrDefault("cachedTokens", 0L);
            String json = String.format(
                    "{\"promptTokens\":%d,\"completionTokens\":%d,\"cachedTokens\":%d,\"totalTokens\":%d}",
                    prompt, completion, cached, prompt + completion);
            messageMapper.updateTokenUsageJson(cmd.messageId(), json);
        }
    }
}
