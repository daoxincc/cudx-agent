package com.cudx.cloud.notify.service;

import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.notify.dto.NoticeInboxQuery;

import java.util.UUID;

/**
 * 站内信核心业务服务接口。
 */
public interface NotifyService {

    /**
     * 幂等落库站内信与收件人记录，并触发跨实例 SSE 实时推送。
     *
     * @param command 通知发送命令
     * @return 消息主表主键 ID
     */
    UUID persistAndDispatch(NoticeSendCommand command);

    /**
     * 分页查询指定用户的站内信收件箱。
     *
     * @param tenantId 租户标识
     * @param userId   接收人用户 ID
     * @param query    分页与筛选条件
     * @return 站内信分页结果
     */
    PageResult<NoticeInboxItemVO> pageInbox(String tenantId, String userId, NoticeInboxQuery query);

    /**
     * 统计指定用户的未读站内信数量。
     *
     * @param tenantId 租户标识
     * @param userId   接收人用户 ID
     * @return 未读条数
     */
    long countUnread(String tenantId, String userId);

    /**
     * 将单条站内信标记为已读。
     *
     * @param tenantId          租户标识
     * @param userId            当前登录用户 ID
     * @param recipientRecordId 收件记录主键 ID
     */
    void markRead(String tenantId, String userId, UUID recipientRecordId);

    /**
     * 将当前用户的全部未读站内信一键标记为已读。
     *
     * @param tenantId 租户标识
     * @param userId   当前登录用户 ID
     * @return 本次标记已读的条数
     */
    int markAllRead(String tenantId, String userId);

    /**
     * 软删除当前用户的单条站内信。
     *
     * @param tenantId          租户标识
     * @param userId            当前登录用户 ID
     * @param recipientRecordId 收件记录主键 ID
     */
    void deleteRecipient(String tenantId, String userId, UUID recipientRecordId);
}
