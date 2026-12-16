package com.cudx.cloud.api.notify.client;

import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.UUID;

/**
 * 消息通知中心（{@code cudx-notify-service}）内部声明式 HTTP 客户端。
 * <p>
 * 用于同步查询未读数或在 {@code cudx.notify.transport=http} 模式下同步直连发信。
 */
@HttpExchange("http://cudx-notify-service/api/v1/notify/internal")
public interface NotifyInternalClient {

    /**
     * 同步发送站内信并返回消息主表 ID。
     *
     * @param command 通知发送命令
     * @return 新建消息 ID（幂等命中时返回已有消息 ID）
     */
    @PostExchange("/send")
    R<UUID> sendSync(@RequestBody NoticeSendCommand command);

    /**
     * 查询指定用户的未读站内信数量。
     *
     * @param userId   用户 ID
     * @param tenantId 租户 ID（可选）
     * @return 未读数量
     */
    @GetExchange("/unread-count/{userId}")
    R<Long> countUnread(
            @PathVariable("userId") String userId,
            @RequestParam(value = "tenantId", required = false) String tenantId
    );
}
