package com.cudx.cloud.api.notify.transport;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.client.NotifyInternalClient;
import com.cudx.cloud.api.notify.config.NotifyClientAutoConfiguration;
import com.cudx.cloud.api.notify.config.NotifyTransportProperties;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link RedisStreamNoticeSender} 运行时 Redis 故障自动降级至 HTTP 投递单元测试。
 */
class RedisStreamNoticeSenderTest {

    @Test
    @DisplayName("Redis Stream 写入失败时自动降级至备用发送器，且双双失败时不阻断主业务")
    void send_fallsBackToHttpWhenRedisUnavailable() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.opsForStream()).thenThrow(new RuntimeException("redis connection refused"));

        NoticeSender fallback = mock(NoticeSender.class);
        NotifyTransportProperties props = new NotifyTransportProperties();
        RedisStreamNoticeSender sender = new RedisStreamNoticeSender(redisTemplate, new ObjectMapper(), props, fallback);

        NoticeSendCommand cmd = new NoticeSendCommand(
                "default",
                null,
                "dedup-1",
                NoticeCategory.SYSTEM,
                NoticeLevel.INFO,
                NoticeChannel.INBOX,
                "审批通过提醒",
                "您的申请已通过",
                List.of(UUID.randomUUID().toString()),
                "WORKFLOW",
                UUID.randomUUID().toString(),
                "/workflow/tasks",
                null,
                "系统",
                Map.of()
        );

        assertDoesNotThrow(() -> sender.send(cmd));
        verify(fallback).send(cmd);

        // 备用发送器也异常时仅记录日志，不阻断主业务
        doThrow(new RuntimeException("http unreachable")).when(fallback).send(cmd);
        assertDoesNotThrow(() -> sender.send(cmd));

        // HttpNoticeSender 与 NotifyClientAutoConfiguration 自动装配覆盖
        NotifyInternalClient internalClient = mock(NotifyInternalClient.class);
        HttpNoticeSender httpSender = new HttpNoticeSender(internalClient);
        httpSender.send(null);
        httpSender.send(cmd);
        verify(internalClient).sendSync(cmd);

        NotifyClientAutoConfiguration autoConfig = new NotifyClientAutoConfiguration();
        @SuppressWarnings("unchecked")
        ObjectProvider<NotifyInternalClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(internalClient);
        assertInstanceOf(RedisStreamNoticeSender.class,
                autoConfig.redisStreamNoticeSender(redisTemplate, new ObjectMapper(), props, provider));
        assertInstanceOf(HttpNoticeSender.class, autoConfig.httpNoticeSender(internalClient));
    }
}
