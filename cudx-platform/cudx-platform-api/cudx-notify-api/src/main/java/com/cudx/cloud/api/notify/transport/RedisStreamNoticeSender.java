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
 * 基于 Redis Stream 的异步通知发送器实现（支持运行时自动降级至 HTTP 直连投递）。
 * <p>
 * 优先使用 {@code XADD ... MAXLEN ~} 写入持久化流；若运行时 Redis 不可用或超时，
 * 自动平滑降级至备用 {@link NoticeSender}（通常为 {@link HttpNoticeSender}），避免通知丢失及阻断主业务事务。
 */
@Slf4j
public class RedisStreamNoticeSender implements NoticeSender {

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final NotifyTransportProperties properties;
    private final NoticeSender fallbackSender;

    /**
     * 构造基于 Redis Stream 的通知发送器（无运行时 HTTP 降级器）。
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
        this(redisTemplate, objectMapper, properties, null);
    }

    /**
     * 构造支持运行时降级的 Redis Stream 通知发送器。
     *
     * @param redisTemplate  Redis 字符串模板
     * @param objectMapper   Jackson 序列化器
     * @param properties     通知传输配置属性
     * @param fallbackSender Redis 不可用时的运行时降级发送器（可为空）
     */
    public RedisStreamNoticeSender(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            NotifyTransportProperties properties,
            NoticeSender fallbackSender
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.fallbackSender = fallbackSender;
    }

    /**
     * 将通知发送命令序列化后异步投递至 Redis Stream；Redis 异常时自动降级至备用发送器。
     *
     * @param command 通知发送命令
     */
    @Override
    public void send(NoticeSendCommand command) {
        if (command == null || command.recipientIds() == null || command.recipientIds().isEmpty()) {
            return;
        }
        try {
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
        } catch (Exception ex) {
            if (fallbackSender != null) {
                log.warn("Redis Stream notice enqueue failed (fallback to HTTP sender), title={}: {}",
                        command.title(), ex.getMessage());
                try {
                    fallbackSender.send(command);
                } catch (Exception fallbackEx) {
                    log.error("Fallback HTTP notice delivery also failed, title={}: {}",
                            command.title(), fallbackEx.getMessage(), fallbackEx);
                }
            } else {
                log.error("Redis Stream notice enqueue failed and no fallback sender available, title={}: {}",
                        command.title(), ex.getMessage());
            }
        }
    }
}
