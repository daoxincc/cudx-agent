package com.cudx.cloud.notify.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.notify.NotifyStreamConstants;
import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.notify.dto.NoticeInboxQuery;
import com.cudx.cloud.notify.dto.NoticePushEvent;
import com.cudx.cloud.notify.entity.NotifyMessageEntity;
import com.cudx.cloud.notify.entity.NotifyRecipientEntity;
import com.cudx.cloud.notify.enums.NotifyErrorCode;
import com.cudx.cloud.notify.mapper.NotifyMessageMapper;
import com.cudx.cloud.notify.mapper.NotifyRecipientMapper;
import com.cudx.cloud.notify.push.NotifySseHub;
import com.cudx.cloud.notify.service.NotifyService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 站内信核心业务服务实现。
 */
@Slf4j
@Service
public class NotifyServiceImpl implements NotifyService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final String DEFAULT_SENDER_NAME = "系统通知";

    private final NotifyMessageMapper messageMapper;
    private final NotifyRecipientMapper recipientMapper;
    private final StringRedisTemplate redisTemplate;
    private final NotifySseHub sseHub;
    private final ObjectMapper objectMapper;

    /**
     * 构造方法，注入消息/收件箱 Mapper、Redis 模板与 SSE 推送中心。
     *
     * @param messageMapper   消息主表 Mapper
     * @param recipientMapper 收件箱关联表 Mapper
     * @param redisTemplate   Redis 字符串模板
     * @param sseHub          本地 SSE 推送中心
     * @param objectMapper    Jackson 序列化器
     */
    public NotifyServiceImpl(
            NotifyMessageMapper messageMapper,
            NotifyRecipientMapper recipientMapper,
            StringRedisTemplate redisTemplate,
            NotifySseHub sseHub,
            ObjectMapper objectMapper
    ) {
        this.messageMapper = messageMapper;
        this.recipientMapper = recipientMapper;
        this.redisTemplate = redisTemplate;
        this.sseHub = sseHub;
        this.objectMapper = objectMapper;
    }

    /**
     * 幂等落库站内信与收件人记录，并向各接收人广播 SSE 实时推送。
     *
     * @param command 通知发送命令
     * @return 消息主表主键 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public UUID persistAndDispatch(NoticeSendCommand command) {
        if (command == null || StrUtil.isBlank(command.title())) {
            // 通知标题不能为空
            throw BusinessException.of(NotifyErrorCode.TITLE_REQUIRED);
        }
        Set<String> recipients = normalizeRecipients(command.recipientIds());
        if (recipients.isEmpty()) {
            // 通知接收人不能为空
            throw BusinessException.of(NotifyErrorCode.RECIPIENTS_REQUIRED);
        }

        String tenantId = StrUtil.blankToDefault(command.tenantId(), TenantConstants.DEFAULT_TENANT);

        // 基于 bizEventId 幂等防重
        String normalizedBizEventId = StrUtil.trimToNull(command.bizEventId());
        if (normalizedBizEventId != null) {
            NotifyMessageEntity existing = findByBizEventId(tenantId, normalizedBizEventId);
            if (existing != null) {
                log.debug("按 bizEventId={} 命中已存在站内信，跳过重复投递", normalizedBizEventId);
                return existing.getId();
            }
        }

        OffsetDateTime now = OffsetDateTime.now();
        NotifyMessageEntity message = new NotifyMessageEntity();
        message.setId(UuidV7Util.nextId());
        message.setTenantId(tenantId);
        message.setOrgId(command.orgId());
        message.setBizEventId(normalizedBizEventId);
        message.setCategory(command.category().name());
        message.setLevel(command.level().name());
        message.setChannel(command.channel().name());
        message.setTitle(command.title().trim());
        message.setContent(StrUtil.nullToEmpty(command.content()));
        message.setBizType(StrUtil.trimToNull(command.bizType()));
        message.setBizId(StrUtil.trimToNull(command.bizId()));
        message.setLinkUrl(StrUtil.trimToNull(command.linkUrl()));
        message.setSenderId(StrUtil.trimToNull(command.senderId()));
        message.setSenderName(StrUtil.blankToDefault(command.senderName(), DEFAULT_SENDER_NAME));
        message.setExtraJson(writeExtraJson(command.extra()));
        message.setCreatedAt(now);
        if (normalizedBizEventId != null) {
            // 使用 PostgreSQL ON CONFLICT DO NOTHING 处理并发唯一键竞争，保持当前事务健康可执行后续查询
            int inserted = messageMapper.insertIgnoreConflict(message);
            if (inserted == 0) {
                NotifyMessageEntity existing = findByBizEventId(tenantId, normalizedBizEventId);
                if (existing != null) {
                    log.debug("并发重复站内信已通过 ON CONFLICT 幂等收敛：bizEventId={}",
                            normalizedBizEventId);
                    return existing.getId();
                }
            }
        } else {
            messageMapper.insert(message);
        }

        Map<String, Object> extraMap = command.extra() != null ? command.extra() : Collections.emptyMap();
        List<NoticePushEvent> pushEvents = new ArrayList<>(recipients.size());
        for (String recipientId : recipients) {
            NotifyRecipientEntity rec = new NotifyRecipientEntity();
            rec.setId(UuidV7Util.nextId());
            rec.setTenantId(tenantId);
            rec.setMessageId(message.getId());
            rec.setRecipientId(recipientId);
            rec.setRead(Boolean.FALSE);
            rec.setDeleted(Boolean.FALSE);
            recipientMapper.insert(rec);

            long unreadCount = countUnread(tenantId, recipientId);
            NoticeInboxItemVO vo = toInboxItemVO(rec, message, extraMap);
            pushEvents.add(new NoticePushEvent(tenantId, recipientId, unreadCount, vo));
        }

        // 广播实时推送事件（多实例共享），延迟至事务提交后发送，避免客户端收到推送时查不到记录或事务回滚误推
        dispatchPushEventsAfterCommit(pushEvents);
        return message.getId();
    }

    /**
     * 按租户与业务事件 ID 查询已存在的站内信主记录（用于幂等防重）。
     *
     * @param tenantId   租户标识
     * @param bizEventId 业务事件唯一标识
     * @return 已存在的站内信实体，不存在时返回 {@code null}
     */
    private NotifyMessageEntity findByBizEventId(String tenantId, String bizEventId) {
        List<NotifyMessageEntity> existingList = messageMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<NotifyMessageEntity>()
                        .eq(NotifyMessageEntity::getTenantId, tenantId)
                        .eq(NotifyMessageEntity::getBizEventId, bizEventId)
        ).getRecords();
        return existingList.isEmpty() ? null : existingList.get(0);
    }

    /**
     * 将站内信实时推送事件延迟至数据库事务提交后分发（无事务时立即分发），避免事务回滚误推或客户端读不到数据。
     *
     * @param pushEvents 待分发的推送事件列表
     */
    private void dispatchPushEventsAfterCommit(List<NoticePushEvent> pushEvents) {
        if (pushEvents == null || pushEvents.isEmpty()) {
            return;
        }
        Runnable dispatcher = () -> {
            for (NoticePushEvent event : pushEvents) {
                publishPushEvent(event);
            }
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatcher.run();
                }
            });
        } else {
            dispatcher.run();
        }
    }

    /**
     * 分页查询指定用户的站内信收件箱。
     *
     * @param tenantId 租户标识
     * @param userId   接收人用户 ID
     * @param query    分页与筛选条件
     * @return 站内信分页结果
     */
    @Override
    public PageResult<NoticeInboxItemVO> pageInbox(String tenantId, String userId, NoticeInboxQuery query) {
        String effectiveTenant = StrUtil.blankToDefault(tenantId, TenantConstants.DEFAULT_TENANT);
        NoticeInboxQuery safeQuery = query != null ? query : new NoticeInboxQuery();
        int pageNum = safeQuery.getPageNum() != null && safeQuery.getPageNum() > 0 ? safeQuery.getPageNum() : 1;
        int pageSize = safeQuery.getPageSize() != null && safeQuery.getPageSize() > 0
                ? Math.min(safeQuery.getPageSize(), MAX_PAGE_SIZE)
                : 20;

        // 若存在消息主表过滤条件（category / keyword），先筛选匹配的消息 ID 集合
        Set<UUID> matchedMessageIds = null;
        if (StrUtil.isNotBlank(safeQuery.getCategory()) || StrUtil.isNotBlank(safeQuery.getKeyword())) {
            LambdaQueryWrapper<NotifyMessageEntity> msgWrapper = new LambdaQueryWrapper<NotifyMessageEntity>()
                    .select(NotifyMessageEntity::getId)
                    .eq(NotifyMessageEntity::getTenantId, effectiveTenant);
            if (StrUtil.isNotBlank(safeQuery.getCategory())) {
                msgWrapper.eq(NotifyMessageEntity::getCategory, safeQuery.getCategory().trim().toUpperCase(Locale.ROOT));
            }
            if (StrUtil.isNotBlank(safeQuery.getKeyword())) {
                String kw = safeQuery.getKeyword().trim();
                msgWrapper.and(w -> w.like(NotifyMessageEntity::getTitle, kw).or().like(NotifyMessageEntity::getContent, kw));
            }
            List<NotifyMessageEntity> matched = messageMapper.selectList(msgWrapper);
            if (matched.isEmpty()) {
                return PageResult.of(List.of(), 0L, pageNum, pageSize);
            }
            matchedMessageIds = new LinkedHashSet<>(matched.size());
            for (NotifyMessageEntity m : matched) {
                matchedMessageIds.add(m.getId());
            }
        }

        LambdaQueryWrapper<NotifyRecipientEntity> recWrapper = new LambdaQueryWrapper<NotifyRecipientEntity>()
                .eq(NotifyRecipientEntity::getTenantId, effectiveTenant)
                .eq(NotifyRecipientEntity::getRecipientId, userId)
                .eq(NotifyRecipientEntity::getDeleted, Boolean.FALSE);
        if (Boolean.TRUE.equals(safeQuery.getOnlyUnread())) {
            recWrapper.eq(NotifyRecipientEntity::getRead, Boolean.FALSE);
        }
        if (matchedMessageIds != null) {
            recWrapper.in(NotifyRecipientEntity::getMessageId, matchedMessageIds);
        }
        recWrapper.orderByDesc(NotifyRecipientEntity::getCreatedAt);

        Page<NotifyRecipientEntity> page = recipientMapper.selectPage(new Page<>(pageNum, pageSize), recWrapper);
        List<NotifyRecipientEntity> records = page.getRecords();
        if (records.isEmpty()) {
            return PageResult.of(List.of(), page.getTotal(), pageNum, pageSize);
        }

        Set<UUID> messageIds = new LinkedHashSet<>(records.size());
        for (NotifyRecipientEntity rec : records) {
            messageIds.add(rec.getMessageId());
        }
        Map<UUID, NotifyMessageEntity> messageMap = new LinkedHashMap<>();
        for (NotifyMessageEntity msg : messageMapper.selectByIds(messageIds)) {
            messageMap.put(msg.getId(), msg);
        }

        List<NoticeInboxItemVO> result = new ArrayList<>(records.size());
        for (NotifyRecipientEntity rec : records) {
            NotifyMessageEntity msg = messageMap.get(rec.getMessageId());
            if (msg != null) {
                result.add(toInboxItemVO(rec, msg, parseExtraJson(msg.getExtraJson())));
            }
        }
        return PageResult.of(result, page.getTotal(), pageNum, pageSize);
    }

    /**
     * 统计指定用户的未读站内信数量。
     *
     * @param tenantId 租户标识
     * @param userId   接收人用户 ID
     * @return 未读条数
     */
    @Override
    public long countUnread(String tenantId, String userId) {
        String effectiveTenant = StrUtil.blankToDefault(tenantId, TenantConstants.DEFAULT_TENANT);
        Long count = recipientMapper.selectCount(
                new LambdaQueryWrapper<NotifyRecipientEntity>()
                        .eq(NotifyRecipientEntity::getTenantId, effectiveTenant)
                        .eq(NotifyRecipientEntity::getRecipientId, userId)
                        .eq(NotifyRecipientEntity::getDeleted, Boolean.FALSE)
                        .eq(NotifyRecipientEntity::getRead, Boolean.FALSE)
        );
        return count != null ? count : 0L;
    }

    /**
     * 将单条站内信标记为已读。
     *
     * @param tenantId          租户标识
     * @param userId            当前登录用户 ID
     * @param recipientRecordId 收件记录主键 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markRead(String tenantId, String userId, UUID recipientRecordId) {
        String effectiveTenant = StrUtil.blankToDefault(tenantId, TenantConstants.DEFAULT_TENANT);
        recipientMapper.update(
                new LambdaUpdateWrapper<NotifyRecipientEntity>()
                        .eq(NotifyRecipientEntity::getId, recipientRecordId)
                        .eq(NotifyRecipientEntity::getTenantId, effectiveTenant)
                        .eq(NotifyRecipientEntity::getRecipientId, userId)
                        .eq(NotifyRecipientEntity::getDeleted, Boolean.FALSE)
                        .eq(NotifyRecipientEntity::getRead, Boolean.FALSE)
                        .set(NotifyRecipientEntity::getRead, Boolean.TRUE)
                        .set(NotifyRecipientEntity::getReadAt, OffsetDateTime.now())
        );
    }

    /**
     * 将当前用户的全部未读站内信一键标记为已读。
     *
     * @param tenantId 租户标识
     * @param userId   当前登录用户 ID
     * @return 本次标记已读的条数
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public int markAllRead(String tenantId, String userId) {
        String effectiveTenant = StrUtil.blankToDefault(tenantId, TenantConstants.DEFAULT_TENANT);
        return recipientMapper.update(
                new LambdaUpdateWrapper<NotifyRecipientEntity>()
                        .eq(NotifyRecipientEntity::getTenantId, effectiveTenant)
                        .eq(NotifyRecipientEntity::getRecipientId, userId)
                        .eq(NotifyRecipientEntity::getDeleted, Boolean.FALSE)
                        .eq(NotifyRecipientEntity::getRead, Boolean.FALSE)
                        .set(NotifyRecipientEntity::getRead, Boolean.TRUE)
                        .set(NotifyRecipientEntity::getReadAt, OffsetDateTime.now())
        );
    }

    /**
     * 软删除当前用户的单条站内信。
     *
     * @param tenantId          租户标识
     * @param userId            当前登录用户 ID
     * @param recipientRecordId 收件记录主键 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRecipient(String tenantId, String userId, UUID recipientRecordId) {
        String effectiveTenant = StrUtil.blankToDefault(tenantId, TenantConstants.DEFAULT_TENANT);
        recipientMapper.update(
                new LambdaUpdateWrapper<NotifyRecipientEntity>()
                        .eq(NotifyRecipientEntity::getId, recipientRecordId)
                        .eq(NotifyRecipientEntity::getTenantId, effectiveTenant)
                        .eq(NotifyRecipientEntity::getRecipientId, userId)
                        .eq(NotifyRecipientEntity::getDeleted, Boolean.FALSE)
                        .set(NotifyRecipientEntity::getDeleted, Boolean.TRUE)
        );
    }

    /**
     * 通过 Redis Pub/Sub 广播实时推送事件，失败时优雅降级为本机直推。
     *
     * @param event 实时推送事件
     */
    private void publishPushEvent(NoticePushEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            redisTemplate.convertAndSend(NotifyStreamConstants.PUSH_TOPIC, json);
        } catch (Exception ex) {
            log.warn("通过 Redis 广播站内信推送事件失败，已降级为本机 SSE 直推：{}", ex.getMessage());
            sseHub.pushToUser(event);
        }
    }

    /**
     * 清洗并去重接收人用户 ID 集合。
     *
     * @param recipientIds 原始接收人列表
     * @return 去重后的有效接收人集合
     */
    private Set<String> normalizeRecipients(List<String> recipientIds) {
        if (recipientIds == null || recipientIds.isEmpty()) {
            return Set.of();
        }
        Set<String> cleaned = new LinkedHashSet<>();
        for (String id : recipientIds) {
            if (StrUtil.isNotBlank(id)) {
                cleaned.add(id.trim());
            }
        }
        return cleaned;
    }

    /**
     * 规范化枚举字符串为大写，为空时使用默认值。
     *
     * @param value        原始值
     * @param defaultValue 默认值
     * @return 规范化后的大写字符串
     */
    private String normalizeEnumName(String value, String defaultValue) {
        return StrUtil.blankToDefault(value, defaultValue).trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 序列化扩展元数据为 JSON 字符串。
     *
     * @param extra 扩展元数据
     * @return JSON 字符串
     */
    private String writeExtraJson(Map<String, Object> extra) {
        if (extra == null || extra.isEmpty()) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(extra);
        } catch (Exception ex) {
            log.warn("序列化站内信扩展元数据失败：{}", ex.getMessage());
            return "{}";
        }
    }

    /**
     * 反序列化扩展元数据 JSON 字符串。
     *
     * @param json JSON 字符串
     * @return 元数据映射
     */
    private Map<String, Object> parseExtraJson(String json) {
        if (StrUtil.isBlank(json) || "{}".equals(json.trim())) {
            return Collections.emptyMap();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("反序列化站内信扩展元数据失败：{}", ex.getMessage(), ex);
            return Collections.emptyMap();
        }
    }

    /**
     * 组装站内信收件箱视图对象。
     *
     * @param rec      收件记录实体
     * @param msg      消息主表实体
     * @param extraMap 扩展元数据
     * @return 收件箱视图对象
     */
    private NoticeInboxItemVO toInboxItemVO(
            NotifyRecipientEntity rec,
            NotifyMessageEntity msg,
            Map<String, Object> extraMap
    ) {
        return new NoticeInboxItemVO(
                rec.getId(),
                msg.getId(),
                NoticeCategory.parseOrDefault(msg.getCategory()),
                NoticeLevel.parseOrDefault(msg.getLevel()),
                msg.getTitle(),
                msg.getContent(),
                msg.getBizType(),
                msg.getBizId(),
                msg.getLinkUrl(),
                msg.getSenderId(),
                msg.getSenderName(),
                Boolean.TRUE.equals(rec.getRead()),
                rec.getReadAt(),
                extraMap,
                msg.getCreatedAt()
        );
    }
}
