package com.cudx.cloud.api.notify.config;

import com.cudx.cloud.api.notify.NotifyStreamConstants;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 通知发送传输层配置属性。
 */
@Data
@ConfigurationProperties(prefix = "cudx.notify")
public class NotifyTransportProperties {

    /**
     * 传输实现策略：{@code redis}（默认，Redis Stream 异步队列）、{@code http}（内部 @HttpExchange 直连），
     * 后续接入 RocketMQ / RabbitMQ / Kafka 时可扩展为 {@code mq}。
     */
    private String transport = "redis";

    /**
     * Redis Stream 队列 Key。
     */
    private String streamKey = NotifyStreamConstants.STREAM_KEY;

    /**
     * Redis Stream 近似最大长度（用于 MAXLEN ~ 裁剪，防止内存无限增长）。
     */
    private long maxStreamLen = 100_000L;
}
