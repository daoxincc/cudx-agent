package com.cudx.cloud.runtime.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.ChatMessageRole;
import com.cudx.cloud.runtime.enums.ChatMessageStatus;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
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
import java.util.Objects;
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
     * 按当前租户、用户与激活组织在 SQL 层过滤并查询最近更新的 50 条会话列表（置顶优先），
     * 同时聚合每个会话累计消耗的输入、输出与缓存 Token 数量。
     */
    @Override
    public List<Map<String, Object>> listSessions() {
        UserContext ctx = requireUser();
        return sessionMapper.selectRecentSessionsWithUsage(ctx.tenantId(), ctx.userId(), ctx.activeOrgUuid());
    }

    /**
     * 聚合查询指定会话累计消耗的输入、输出与缓存 Token 统计（强校验当前用户归属）。
     *
     * @param sessionId 会话 ID
     * @return 包含 {@code promptTokens}、{@code completionTokens}、{@code cachedTokens} 的统计映射
     */
    @Override
    public Map<String, Long> getSessionTokenUsage(UUID sessionId) {
        assertSessionOwned(sessionId);
        return getSessionTokenUsageInternal(sessionId);
    }

    /**
     * 内部回调使用的会话累计 Token 消耗查询（供已校验归属后的异步流式结束回调使用）。
     *
     * @param sessionId 会话 ID
     * @return 包含 {@code promptTokens}、{@code completionTokens}、{@code cachedTokens} 的统计映射
     */
    @Override
    public Map<String, Long> getSessionTokenUsageInternal(UUID sessionId) {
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
     * 校验指定会话是否存在且归属于当前登录用户与租户（越权或不存在时 Fail-Closed 拒绝）。
     *
     * @param sessionId 会话 ID
     */
    @Override
    public void assertSessionOwned(UUID sessionId) {
        UserContext ctx = requireUser();
        requireOwnedSession(sessionId, ctx);
    }

    /**
     * 创建新会话（严格绑定当前租户、激活组织与登录用户）。
     */
    @Override
    public UUID createSession(String title, UUID modelDefinitionId) {
        return createSession(title, modelDefinitionId, null);
    }

    /**
     * 创建绑定指定 Agent 应用的新会话（严格绑定当前租户、激活组织与登录用户）。
     */
    @Override
    public UUID createSession(String title, UUID modelDefinitionId, UUID agentAppId) {
        UserContext ctx = requireUser();
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        ChatSessionEntity entity = new ChatSessionEntity();
        entity.setId(id);
        entity.setTenantId(ctx.tenantId());
        entity.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        entity.setUserId(ctx.userId());
        entity.setTitle((title == null || title.isBlank()) ? "新对话" : title);
        entity.setAgentAppId(agentAppId);
        entity.setModelDefinitionId(modelDefinitionId);
        entity.setWebSearchEnabled(false);
        entity.setPinned(false);
        sessionMapper.insert(entity);
        return id;
    }

    /**
     * 完整落库指定消息的思考链步骤与引用来源。
     */
    @Override
    public void saveMessageRichMetadata(UUID messageId, String thoughtStepsJson, String citationsJson) {
        String safeSteps = (thoughtStepsJson != null && !thoughtStepsJson.isBlank()) ? thoughtStepsJson : "[]";
        String safeCitations = (citationsJson != null && !citationsJson.isBlank()) ? citationsJson : "[]";
        messageMapper.updateRichMetadataJson(messageId, safeSteps, safeCitations);
    }

    /**
     * 读取指定会话的滚动摘要。
     */
    @Override
    public String getRollingSummaryInternal(UUID sessionId) {
        ChatSessionEntity session = sessionMapper.selectById(sessionId);
        return session != null ? session.getRollingSummary() : null;
    }

    /**
     * 更新指定会话的滚动摘要。
     */
    @Override
    public void updateRollingSummaryInternal(UUID sessionId, String summary, UUID untilMsgId) {
        sessionMapper.update(new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .set(ChatSessionEntity::getRollingSummary, summary)
                .set(ChatSessionEntity::getSummaryUntilMsgId, untilMsgId)
                .set(ChatSessionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 更新指定会话绑定的模型定义 ID（强校验当前用户归属）。
     *
     * @param sessionId         会话 ID
     * @param modelDefinitionId 新绑定的模型定义 ID
     */
    @Override
    public void updateSessionModel(UUID sessionId, UUID modelDefinitionId) {
        UserContext ctx = requireUser();
        requireOwnedSession(sessionId, ctx);
        sessionMapper.update(new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .eq(ChatSessionEntity::getTenantId, ctx.tenantId())
                .eq(ChatSessionEntity::getUserId, ctx.userId())
                .set(ChatSessionEntity::getModelDefinitionId, modelDefinitionId)
                .set(ChatSessionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 更新指定会话绑定的 Agent 应用 ID（强校验当前用户归属，允许传 {@code null} 切回通用助手）。
     *
     * @param sessionId  会话 ID
     * @param agentAppId 新绑定的 Agent 应用 ID（可为 null）
     */
    @Override
    public void updateSessionAgentApp(UUID sessionId, UUID agentAppId) {
        UserContext ctx = requireUser();
        requireOwnedSession(sessionId, ctx);
        sessionMapper.update(new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .eq(ChatSessionEntity::getTenantId, ctx.tenantId())
                .eq(ChatSessionEntity::getUserId, ctx.userId())
                .set(ChatSessionEntity::getAgentAppId, agentAppId)
                .set(ChatSessionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 查询指定会话当前绑定的 Agent 应用 ID（内部回调使用，调用前需已完成会话归属校验）。
     *
     * @param sessionId 会话 ID
     * @return 绑定的 Agent 应用 ID，未绑定时返回 {@code null}
     */
    @Override
    public UUID getSessionAgentAppIdInternal(UUID sessionId) {
        if (sessionId == null) {
            return null;
        }
        ChatSessionEntity session = sessionMapper.selectById(sessionId);
        return session != null ? session.getAgentAppId() : null;
    }

    /**
     * 重命名指定会话（强校验当前用户归属）。
     *
     * @param sessionId 会话 ID
     * @param title     新会话标题（自动去除首尾空白并截断至 256 字符）
     */
    @Override
    public void renameSession(UUID sessionId, String title) {
        UserContext ctx = requireUser();
        requireOwnedSession(sessionId, ctx);
        String normalized = (title == null || title.isBlank()) ? "新对话" : title.trim();
        if (normalized.length() > 256) {
            normalized = normalized.substring(0, 256);
        }
        sessionMapper.update(new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .eq(ChatSessionEntity::getTenantId, ctx.tenantId())
                .eq(ChatSessionEntity::getUserId, ctx.userId())
                .set(ChatSessionEntity::getTitle, normalized)
                .set(ChatSessionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 更新指定会话的置顶状态（强校验当前用户归属）。
     *
     * @param sessionId 会话 ID
     * @param pinned    true 表示置顶并记录置顶时间，false 表示取消置顶
     */
    @Override
    public void updateSessionPin(UUID sessionId, boolean pinned) {
        UserContext ctx = requireUser();
        requireOwnedSession(sessionId, ctx);
        sessionMapper.update(new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .eq(ChatSessionEntity::getTenantId, ctx.tenantId())
                .eq(ChatSessionEntity::getUserId, ctx.userId())
                .set(ChatSessionEntity::getPinned, pinned)
                .set(ChatSessionEntity::getPinnedAt, pinned ? OffsetDateTime.now() : null));
    }

    /**
     * 删除会话，并在应用层事务内级联清理关联的消息流水（强校验当前用户归属）。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteSession(UUID sessionId) {
        UserContext ctx = requireUser();
        requireOwnedSession(sessionId, ctx);
        messageMapper.delete(new LambdaQueryWrapper<ChatMessageEntity>()
                .eq(ChatMessageEntity::getSessionId, sessionId));
        sessionMapper.delete(new LambdaQueryWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .eq(ChatSessionEntity::getTenantId, ctx.tenantId())
                .eq(ChatSessionEntity::getUserId, ctx.userId()));
    }

    /**
     * 按时间正序查询指定会话的全部历史消息（强校验当前用户归属）。
     */
    @Override
    public List<Map<String, Object>> listMessages(UUID sessionId) {
        assertSessionOwned(sessionId);
        return messageMapper.selectMessagesBySessionId(sessionId);
    }

    /**
     * 获取当前已认证用户上下文，缺失登录态或租户标识时按 Fail-Closed 策略拒绝。
     *
     * @return 当前用户上下文
     */
    private UserContext requireUser() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated() || ctx.tenantId() == null || ctx.tenantId().isBlank()) {
            // 未登录或缺少租户上下文
            throw BusinessException.of(RuntimeErrorCode.TENANT_CONTEXT_MISSING);
        }
        return ctx;
    }

    /**
     * 校验指定会话归属当前登录用户、租户与激活组织。
     *
     * @param sessionId 会话 ID
     * @param ctx       当前用户上下文
     * @return 校验通过的会话实体
     */
    private ChatSessionEntity requireOwnedSession(UUID sessionId, UserContext ctx) {
        if (sessionId == null) {
            // 会话 ID 不能为空
            throw BusinessException.of(RuntimeErrorCode.SESSION_ID_REQUIRED);
        }
        ChatSessionEntity session = sessionMapper.selectById(sessionId);
        if (session == null
                || !Objects.equals(ctx.tenantId(), session.getTenantId())
                || !Objects.equals(ctx.userId(), session.getUserId())) {
            // 会话不存在或无权访问
            throw BusinessException.of(RuntimeErrorCode.SESSION_NOT_FOUND_OR_FORBIDDEN);
        }
        UUID activeOrg = ctx.activeOrgUuid();
        if (activeOrg != null && session.getOrgId() != null && !activeOrg.equals(session.getOrgId())) {
            // 该会话不属于当前激活组织，请切换组织后访问
            throw BusinessException.of(RuntimeErrorCode.SESSION_ORG_MISMATCH);
        }
        return session;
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
                .eq(ChatMessageEntity::getStatus, ChatMessageStatus.DONE.name())
                .in(ChatMessageEntity::getRole, List.of(
                        ChatMessageRole.USER.name(), ChatMessageRole.ASSISTANT.name()))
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
        messageMapper.insert(entity);

        sessionMapper.update(new LambdaUpdateWrapper<ChatSessionEntity>()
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
        LambdaUpdateWrapper<ChatMessageEntity> updateWrapper = new LambdaUpdateWrapper<ChatMessageEntity>()
                .eq(ChatMessageEntity::getId, cmd.messageId())
                .set(ChatMessageEntity::getContent, cmd.content())
                .set(ChatMessageEntity::getThinkingContent, normalizedThinking)
                .set(ChatMessageEntity::getStatus, cmd.status());

        Map<String, Long> tokenUsage = cmd.tokenUsage();
        if (tokenUsage != null && !tokenUsage.isEmpty()) {
            updateWrapper
                    .set(ChatMessageEntity::getPromptTokens, tokenUsage.getOrDefault("promptTokens", 0L))
                    .set(ChatMessageEntity::getCompletionTokens, tokenUsage.getOrDefault("completionTokens", 0L))
                    .set(ChatMessageEntity::getCachedTokens, tokenUsage.getOrDefault("cachedTokens", 0L));
        }
        messageMapper.update(updateWrapper);
    }
}
