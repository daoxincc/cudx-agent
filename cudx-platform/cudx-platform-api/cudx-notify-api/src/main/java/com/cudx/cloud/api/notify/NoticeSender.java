package com.cudx.cloud.api.notify;

import com.cudx.cloud.api.notify.dto.NoticeSendCommand;

/**
 * 统一站内信/通知发送门面接口。
 * <p>
 * 各业务微服务仅依赖此接口发送通知，不感知底层传输介质；
 * 通过配置 {@code cudx.notify.transport} 可在 {@code redis}（Redis Stream）、{@code mq}（RocketMQ/RabbitMQ/Kafka 扩展）与
 * {@code http}（{@code @HttpExchange} 同步直连）之间无缝切换。
 */
public interface NoticeSender {

    /**
     * 发送站内信/通知消息。
     *
     * @param command 通知发送命令
     */
    void send(NoticeSendCommand command);
}
