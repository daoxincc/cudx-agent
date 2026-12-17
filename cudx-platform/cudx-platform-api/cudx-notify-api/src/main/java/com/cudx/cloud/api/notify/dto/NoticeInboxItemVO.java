package com.cudx.cloud.api.notify.dto;

import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeLevel;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * 站内信收件箱条目视图对象（用于列表分页与 SSE 实时推送）。
 *
 * @param recipientRecordId 收件记录主键 ID（用于标记已读/删除）
 * @param messageId         消息主表主键 ID
 * @param category          消息分类
 * @param level             紧急级别
 * @param title             消息标题
 * @param content           消息正文
 * @param bizType           关联业务类型
 * @param bizId             关联业务单据 ID
 * @param linkUrl           点击跳转的前端路由路径
 * @param senderId          发送人 ID
 * @param senderName        发送人名称
 * @param read              是否已读
 * @param readAt            已读时间
 * @param extra             扩展元数据
 * @param createdAt         创建时间
 */
public record NoticeInboxItemVO(
        UUID recipientRecordId,
        UUID messageId,
        NoticeCategory category,
        NoticeLevel level,
        String title,
        String content,
        String bizType,
        String bizId,
        String linkUrl,
        String senderId,
        String senderName,
        boolean read,
        OffsetDateTime readAt,
        Map<String, Object> extra,
        OffsetDateTime createdAt
) {
}
