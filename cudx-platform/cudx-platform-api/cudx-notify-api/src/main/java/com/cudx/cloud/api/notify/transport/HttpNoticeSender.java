package com.cudx.cloud.api.notify.transport;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.client.NotifyInternalClient;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;

/**
 * 基于内部 {@code @HttpExchange} 客户端的同步直连通知发送器实现（用于无队列环境或显式指定 HTTP 模式）。
 */
public class HttpNoticeSender implements NoticeSender {

    private final NotifyInternalClient notifyInternalClient;

    /**
     * 构造基于 HTTP 的通知发送器。
     *
     * @param notifyInternalClient 通知中心内部声明式 HTTP 客户端
     */
    public HttpNoticeSender(NotifyInternalClient notifyInternalClient) {
        this.notifyInternalClient = notifyInternalClient;
    }

    /**
     * 通过内部声明式 HTTP 接口同步发送通知。
     *
     * @param command 通知发送命令
     */
    @Override
    public void send(NoticeSendCommand command) {
        if (command == null || command.recipientIds() == null || command.recipientIds().isEmpty()) {
            return;
        }
        notifyInternalClient.sendSync(command);
    }
}
