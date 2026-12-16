package com.cudx.cloud.api.notify.transport;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.NotifyStreamConstants;
import com.cudx.cloud.api.notify.config.NotifyTransportProperties;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

/**
 * 基于 Redis Stream 的异步通知发送器实现。
 * <p>
 * 使用 {@code XADD ... MAXLEN ~} 写入持久化流，配合消费者组与 ACK 机制实现类 MQ 的可靠异步投递。
 */
@Slf4j
public class RedisStreamNoticeSender implements NoticeSender {

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final NotifyTransportProperties properties;

    /**
     * 构造基于 Redis Stream 的通知发送器。
     *
     * @param redisTemplate Redis 字符串模板
     * @param objectMapper  Jackson 序列化器
     * @param properties    通知传输配置属性
     */
    public RedisStreamNoticeSender(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            NotifyTransportProperties properties
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * 将通知发送命令序列化后异步投递至 Redis Stream。
     *
     * @param command 通知发送命令
     */
    @Override
    public void send(NoticeSendCommand command) {
        if (command == null || command.recipientIds() == null || command.recipientIds().isEmpty()) {
            return;
        }
        String json = objectMapper.writeValueAsString(command);
        MapRecord<String, String, String> record = StreamRecords
                .string(Map.of(NotifyStreamConstants.PAYLOAD_FIELD, json))
                .withStreamKey(properties.getStreamKey());
        RedisStreamCommands.XAddOptions options = RedisStreamCommands.XAddOptions
                .maxlen(properties.getMaxStreamLen())
                .approximateTrimming(true);
        RecordId recordId = redisTemplate.opsForStream().add(record, options);
        log.debug("Enqueued notice to Redis Stream [{}], recordId={}, title={}",
                properties.getStreamKey(), recordId, command.title());
    }
}
