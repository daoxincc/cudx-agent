package com.cudx.cloud.api.notify.dto;

import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 统一站内信/通知发送命令对象。
 * <p>
 * 无论底层传输为 Redis Stream、MQ 还是内部 HTTP，调用方均统一构造此命令并交由 {@code NoticeSender} 发送。
 *
 * @param tenantId     租户标识（为空默认 {@code default}）
 * @param orgId        所属组织 ID（可选）
 * @param bizEventId   业务幂等事件号（可选，非空时消费端按 {@code (tenantId, bizEventId)} 去重）
 * @param category     消息分类（为空默认 {@link NoticeCategory#SYSTEM}）
 * @param level        紧急级别（为空默认 {@link NoticeLevel#INFO}）
 * @param channel      触达渠道（为空默认 {@link NoticeChannel#INBOX}）
 * @param title        通知标题（必填）
 * @param content      通知正文内容
 * @param recipientIds 目标接收人用户 ID 列表（必填且非空）
 * @param bizType      关联业务类型（可选）
 * @param bizId        关联业务单据 ID（可选）
 * @param linkUrl      点击跳转的前端路由路径（可选，如 {@code /audit/data-changes}）
 * @param senderId     发送人 ID（系统消息可为空）
 * @param senderName   发送人显示名称（为空默认「系统通知」）
 * @param extra        扩展元数据映射（可选）
 */
public record NoticeSendCommand(
        String tenantId,
        UUID orgId,
        String bizEventId,
        NoticeCategory category,
        NoticeLevel level,
        NoticeChannel channel,
        String title,
        String content,
        List<String> recipientIds,
        String bizType,
        String bizId,
        String linkUrl,
        String senderId,
        String senderName,
        Map<String, Object> extra
) {
    /**
     * 紧凑构造器：为可空枚举字段填充安全默认值。
     */
    public NoticeSendCommand {
        if (category == null) {
            category = NoticeCategory.SYSTEM;
        }
        if (level == null) {
            level = NoticeLevel.INFO;
        }
        if (channel == null) {
            channel = NoticeChannel.INBOX;
        }
    }
}
