package com.cudx.cloud.api.notify.config;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.client.NotifyInternalClient;
import com.cudx.cloud.api.notify.transport.HttpNoticeSender;
import com.cudx.cloud.api.notify.transport.RedisStreamNoticeSender;
import com.cudx.cloud.common.config.ServiceClientConfig;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * 通知发送客户端自动装配。
 * <p>
 * 默认优先装配基于 Redis Stream 的 {@link RedisStreamNoticeSender}；若未启用 Redis 或显式配置
 * {@code cudx.notify.transport=http}，则回退装配 {@link HttpNoticeSender}。
 * 后续接入独立 MQ 时只需提供自定义 {@link NoticeSender} Bean 即可自动覆盖。
 */
@AutoConfiguration(after = ServiceClientConfig.class)
@EnableConfigurationProperties(NotifyTransportProperties.class)
public class NotifyClientAutoConfiguration {

    /**
     * 装配基于 Redis Stream 的异步通知发送器（默认策略）。
     *
     * @param redisTemplate Redis 字符串模板
     * @param objectMapper  Jackson 序列化器
     * @param properties    通知传输配置
     * @return Redis Stream 通知发送器
     */
    @Bean
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnProperty(prefix = "cudx.notify", name = "transport", havingValue = "redis", matchIfMissing = true)
    @ConditionalOnMissingBean(NoticeSender.class)
    public NoticeSender redisStreamNoticeSender(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            NotifyTransportProperties properties,
            ObjectProvider<NotifyInternalClient> notifyInternalClientProvider
    ) {
        NotifyInternalClient internalClient = notifyInternalClientProvider.getIfAvailable();
        NoticeSender fallback = internalClient != null ? new HttpNoticeSender(internalClient) : null;
        return new RedisStreamNoticeSender(redisTemplate, objectMapper, properties, fallback);
    }

    /**
     * 装配基于内部 {@code @HttpExchange} 的通知发送器（HTTP 模式或无 Redis 时的兜底实现）。
     *
     * @param notifyInternalClient 通知中心内部声明式客户端
     * @return HTTP 通知发送器
     */
    @Bean
    @ConditionalOnBean(NotifyInternalClient.class)
    @ConditionalOnMissingBean(NoticeSender.class)
    public NoticeSender httpNoticeSender(NotifyInternalClient notifyInternalClient) {
        return new HttpNoticeSender(notifyInternalClient);
    }
}
