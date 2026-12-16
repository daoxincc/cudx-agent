package com.cudx.cloud.notify.dto;

import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;

/**
 * 通过 Redis Pub/Sub 跨实例广播的站内信实时推送事件载荷。
 *
 * @param tenantId    租户标识
 * @param recipientId 目标接收人用户 ID
 * @param unreadCount 接收人最新未读总数
 * @param item        新到达的站内信视图对象
 */
public record NoticePushEvent(
        String tenantId,
        String recipientId,
        long unreadCount,
        NoticeInboxItemVO item
) {
}
