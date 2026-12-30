package com.cudx.cloud.runtime.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.MemoryCategory;
import com.cudx.cloud.runtime.enums.MemoryStatus;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.mapper.LongTermMemoryMapper;
import com.cudx.cloud.runtime.service.MemoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * 长期记忆（{@code agent_runtime.long_term_memory}）管理、召回与异步提炼服务实现。
 */
@Service
public class MemoryServiceImpl implements MemoryService {

    private static final Logger log = LoggerFactory.getLogger(MemoryServiceImpl.class);
    private static final int RECALL_LIMIT = 5;
    private static final List<String> MEMORY_TRIGGERS = List.of(
            "记住", "请记住", "我叫", "我的名字", "我是", "我负责", "我偏好", "我喜欢", "以后请", "默认使用", "remember"
    );

    private final LongTermMemoryMapper memoryMapper;

    /**
     * 构造长期记忆业务服务实现。
     *
     * @param memoryMapper 长期记忆 Mapper
     */
    public MemoryServiceImpl(LongTermMemoryMapper memoryMapper) {
        this.memoryMapper = memoryMapper;
    }

    /** 查询当前登录用户的全部活跃长期记忆。 */
    @Override
    public List<LongTermMemoryEntity> listMyMemories(String category, String keyword) {
        UserContext ctx = requireUser();
        LambdaQueryWrapper<LongTermMemoryEntity> qw = new LambdaQueryWrapper<LongTermMemoryEntity>()
                .eq(LongTermMemoryEntity::getTenantId, ctx.tenantId())
                .eq(LongTermMemoryEntity::getUserId, ctx.userId())
                .eq(LongTermMemoryEntity::getStatus, MemoryStatus.ACTIVE.name())
                .orderByDesc(LongTermMemoryEntity::getUpdatedAt);
        if (category != null && !category.isBlank()) {
            qw.eq(LongTermMemoryEntity::getCategory, category.trim().toUpperCase(Locale.ROOT));
        }
        if (keyword != null && !keyword.isBlank()) {
            qw.like(LongTermMemoryEntity::getContent, keyword.trim());
        }
        return memoryMapper.selectPage(new Page<>(1, 100, false), qw).getRecords();
    }

    /** 用户手动新增一条长期记忆。 */
    @Override
    public UUID createMyMemory(SaveMemoryCommand cmd) {
        UserContext ctx = requireUser();
        if (cmd == null || cmd.content() == null || cmd.content().isBlank()) {
            // 记忆内容不能为空
            throw BusinessException.of(RuntimeErrorCode.MEMORY_CONTENT_REQUIRED);
        }
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        LongTermMemoryEntity entity = new LongTermMemoryEntity();
        entity.setId(id);
        entity.setTenantId(ctx.tenantId());
        entity.setUserId(ctx.userId());
        entity.setAgentId(cmd.agentId() != null && !cmd.agentId().isBlank() ? cmd.agentId().trim() : "default_agent");
        entity.setScope("USER");
        entity.setCategory(normalizeCategory(cmd.category()));
        entity.setContent(cmd.content().trim());
        entity.setImportance(normalizeImportance(cmd.importance()));
        entity.setAccessCount(0);
        entity.setStatus(MemoryStatus.ACTIVE.name());
        memoryMapper.insert(entity);
        return id;
    }

    /** 用户编辑自己的一条长期记忆。 */
    @Override
    public void updateMyMemory(UUID memoryId, SaveMemoryCommand cmd) {
        UserContext ctx = requireUser();
        if (cmd == null || cmd.content() == null || cmd.content().isBlank()) {
            // 记忆内容不能为空
            throw BusinessException.of(RuntimeErrorCode.MEMORY_CONTENT_REQUIRED);
        }
        LongTermMemoryEntity existing = requireOwnedMemory(memoryId, ctx);
        existing.setCategory(normalizeCategory(cmd.category()));
        existing.setContent(cmd.content().trim());
        if (cmd.importance() != null) {
            existing.setImportance(normalizeImportance(cmd.importance()));
        }
        memoryMapper.updateById(existing);
    }

    /** 用户删除自己的一条长期记忆（软删除）。 */
    @Override
    public void deleteMyMemory(UUID memoryId) {
        UserContext ctx = requireUser();
        requireOwnedMemory(memoryId, ctx);
        memoryMapper.update(new LambdaUpdateWrapper<LongTermMemoryEntity>()
                .eq(LongTermMemoryEntity::getId, memoryId)
                .eq(LongTermMemoryEntity::getTenantId, ctx.tenantId())
                .eq(LongTermMemoryEntity::getUserId, ctx.userId())
                .set(LongTermMemoryEntity::getStatus, MemoryStatus.DELETED.name())
                .set(LongTermMemoryEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /** 对话前召回与当前问题相关的长期记忆（结合关键词重合度、重要度与近期活跃度排序）。 */
    @Override
    public List<LongTermMemoryEntity> recallRelevantMemories(String tenantId, String userId, String agentId, String query) {
        if (tenantId == null || userId == null) {
            return List.of();
        }
        String normalizedQuery = query != null ? query.toLowerCase(Locale.ROOT) : "";
        String normalizedAgent = (agentId != null && !agentId.isBlank()) ? agentId : "default_agent";
        LambdaQueryWrapper<LongTermMemoryEntity> qw = new LambdaQueryWrapper<LongTermMemoryEntity>()
                .eq(LongTermMemoryEntity::getTenantId, tenantId)
                .eq(LongTermMemoryEntity::getUserId, userId)
                .eq(LongTermMemoryEntity::getStatus, MemoryStatus.ACTIVE.name())
                .and(w -> w.eq(LongTermMemoryEntity::getAgentId, "default_agent")
                        .or()
                        .eq(LongTermMemoryEntity::getAgentId, normalizedAgent))
                .orderByDesc(LongTermMemoryEntity::getImportance)
                .orderByDesc(LongTermMemoryEntity::getUpdatedAt);
        List<LongTermMemoryEntity> pool = memoryMapper.selectPage(new Page<>(1, 40, false), qw).getRecords();
        if (pool == null || pool.isEmpty()) {
            return List.of();
        }
        List<LongTermMemoryEntity> ranked = pool.stream()
                .sorted(Comparator.comparingDouble((LongTermMemoryEntity m) -> scoreMemory(m, normalizedQuery)).reversed())
                .limit(RECALL_LIMIT)
                .toList();

        OffsetDateTime now = OffsetDateTime.now();
        for (LongTermMemoryEntity m : ranked) {
            int nextCount = (m.getAccessCount() != null ? m.getAccessCount() : 0) + 1;
            memoryMapper.update(new LambdaUpdateWrapper<LongTermMemoryEntity>()
                    .eq(LongTermMemoryEntity::getId, m.getId())
                    .set(LongTermMemoryEntity::getAccessCount, nextCount)
                    .set(LongTermMemoryEntity::getLastAccessedAt, now));
        }
        return ranked;
    }

    /** 对话后异步提炼高价值用户偏好或事实记忆并去重落库。 */
    @Override
    public void extractAndSaveMemoryAsync(String tenantId, String userId, String agentId, UUID sessionId, String userText) {
        if (userText == null || userText.isBlank() || userText.length() < 6 || userText.length() > 500) {
            return;
        }
        String lower = userText.toLowerCase(Locale.ROOT);
        boolean matched = MEMORY_TRIGGERS.stream().anyMatch(lower::contains);
        if (!matched) {
            return;
        }
        Thread.startVirtualThread(UserContextHolder.wrap(() -> {
            try {
                String cleaned = userText.trim();
                Long dup = memoryMapper.selectCount(new LambdaQueryWrapper<LongTermMemoryEntity>()
                        .eq(LongTermMemoryEntity::getTenantId, tenantId)
                        .eq(LongTermMemoryEntity::getUserId, userId)
                        .eq(LongTermMemoryEntity::getStatus, MemoryStatus.ACTIVE.name())
                        .eq(LongTermMemoryEntity::getContent, cleaned));
                if (dup != null && dup > 0) {
                    return;
                }
                String category = (lower.contains("偏好") || lower.contains("喜欢") || lower.contains("以后请") || lower.contains("默认使用"))
                        ? MemoryCategory.PROFILE.name() : MemoryCategory.FACT.name();
                OffsetDateTime now = OffsetDateTime.now();
                LongTermMemoryEntity entity = new LongTermMemoryEntity();
                entity.setId(UuidV7Util.nextId());
                entity.setTenantId(tenantId);
                entity.setUserId(userId);
                entity.setAgentId(agentId != null && !agentId.isBlank() ? agentId : "default_agent");
                entity.setScope("USER");
                entity.setCategory(category);
                entity.setContent(cleaned);
                entity.setImportance(0.75f);
                entity.setSourceSessionId(sessionId);
                entity.setAccessCount(0);
                entity.setStatus(MemoryStatus.ACTIVE.name());
                memoryMapper.insert(entity);
            } catch (Exception ex) {
                log.warn("异步提炼长期记忆失败: userId={}, reason={}", userId, ex.getMessage());
            }
        }));
    }

    /**
     * 计算单条记忆与当前问句的相关性综合得分（偏好类记忆具备基础保底分）。
     *
     * @param m               长期记忆实体
     * @param normalizedQuery 小写规范化后的当前问句
     * @return 综合相关性得分
     */
    private double scoreMemory(LongTermMemoryEntity m, String normalizedQuery) {
        double base = (m.getImportance() != null ? m.getImportance() : 0.5) * 0.6;
        if (MemoryCategory.PROFILE.name().equalsIgnoreCase(m.getCategory())) {
            base += 0.3;
        }
        if (!normalizedQuery.isEmpty() && m.getContent() != null) {
            String lowerContent = m.getContent().toLowerCase(Locale.ROOT);
            int hits = 0;
            for (int i = 0; i < normalizedQuery.length() - 1; i++) {
                String bigram = normalizedQuery.substring(i, i + 2);
                if (!bigram.isBlank() && lowerContent.contains(bigram)) {
                    hits++;
                }
            }
            base += Math.min(1.0, hits * 0.15);
        }
        return base;
    }

    /**
     * 校验指定记忆归属当前登录用户与租户。
     *
     * @param memoryId 长期记忆主键
     * @param ctx      当前登录用户上下文
     * @return 校验通过的长期记忆实体
     */
    private LongTermMemoryEntity requireOwnedMemory(UUID memoryId, UserContext ctx) {
        LongTermMemoryEntity entity = memoryMapper.selectById(memoryId);
        if (entity == null
                || !MemoryStatus.ACTIVE.name().equals(entity.getStatus())
                || !Objects.equals(ctx.tenantId(), entity.getTenantId())
                || !Objects.equals(ctx.userId(), entity.getUserId())) {
            // 记忆条目不存在或无权操作
            throw BusinessException.of(RuntimeErrorCode.MEMORY_NOT_FOUND);
        }
        return entity;
    }

    /**
     * 获取当前已认证用户上下文。
     *
     * @return 已认证且包含租户标识的用户上下文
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
     * 规范化记忆类别。
     *
     * @param category 原始类别名称
     * @return 规范化后的记忆类别编码
     */
    private String normalizeCategory(String category) {
        if (MemoryCategory.PROFILE.name().equalsIgnoreCase(category)) {
            return MemoryCategory.PROFILE.name();
        }
        if (MemoryCategory.EPISODIC.name().equalsIgnoreCase(category)) {
            return MemoryCategory.EPISODIC.name();
        }
        return MemoryCategory.FACT.name();
    }

    /**
     * 规范化重要度区间至 [0.1, 1.0]。
     *
     * @param importance 原始重要度分值
     * @return 约束在有效区间内的重要度分值
     */
    private float normalizeImportance(Float importance) {
        if (importance == null) {
            return 0.7f;
        }
        return Math.max(0.1f, Math.min(1.0f, importance));
    }
}
