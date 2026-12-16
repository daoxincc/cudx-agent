package com.cudx.cloud.notify.push;

import com.cudx.cloud.api.notify.NotifyStreamConstants;
import com.cudx.cloud.notify.dto.NoticePushEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

/**
 * 基于 Redis Pub/Sub 的跨实例站内信实时推送订阅配置。
 * <p>
 * 多实例部署时，消费落库节点向 {@code cudx:notify:push} 发布事件，所有实例订阅后按需推送给本机在线 SSE 连接。
 */
@Slf4j
@Configuration
public class NotifyPushRedisConfig {

    /**
     * 注册 Redis Pub/Sub 消息监听容器，将推送事件分发至本地 {@link NotifySseHub}。
     *
     * @param connectionFactory Redis 连接工厂
     * @param sseHub            本地 SSE 连接中心
     * @param objectMapper      Jackson 序列化器
     * @return Redis 消息监听容器
     */
    @Bean
    public RedisMessageListenerContainer notifyPushListenerContainer(
            RedisConnectionFactory connectionFactory,
            NotifySseHub sseHub,
            ObjectMapper objectMapper
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(
                (Message message, byte[] pattern) -> {
                    try {
                        String json = new String(message.getBody(), StandardCharsets.UTF_8);
                        NoticePushEvent event = objectMapper.readValue(json, NoticePushEvent.class);
                        sseHub.pushToUser(event);
                    } catch (Exception ex) {
                        log.warn("Failed to dispatch Redis push notice event: {}", ex.getMessage());
                    }
                },
                new ChannelTopic(NotifyStreamConstants.PUSH_TOPIC)
        );
        return container;
    }
}
