package com.cudx.cloud.notify.mq;

import com.cudx.cloud.api.notify.NotifyStreamConstants;
import com.cudx.cloud.api.notify.config.NotifyTransportProperties;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.notify.service.NotifyService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 Redis Stream 消费组的异步站内信消费者。
 * <p>
 * 使用虚拟线程轮询 {@code XREADGROUP} 拉取通知消息，落库与 SSE 广播成功后执行 {@code XACK}；
 * 后续若整体切换至 RocketMQ / RabbitMQ / Kafka，只需关闭 {@code cudx.notify.consumer-enabled=false} 并启用对应 MQ Listener。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "cudx.notify", name = "consumer-enabled", havingValue = "true", matchIfMissing = true)
public class NotifyStreamConsumer {

    private static final long INITIAL_BACKOFF_MS = 3_000L;
    private static final long MAX_BACKOFF_MS = 30_000L;
    private static final long PENDING_RECLAIM_INTERVAL_MS = 30_000L;
    private static final Duration PENDING_MIN_IDLE = Duration.ofSeconds(30);
    private static final long MAX_DELIVERY_ATTEMPTS = 5L;
    private static final int PENDING_BATCH_SIZE = 20;
    private static final int MAX_PENDING_BATCHES_PER_ROUND = 10;
    private static final String DLQ_STREAM_SUFFIX = ":dlq";

    private final StringRedisTemplate redisTemplate;
    private final NotifyService notifyService;
    private final ObjectMapper objectMapper;
    private final NotifyTransportProperties properties;
    private final String consumerName;

    private final AtomicBoolean running = new AtomicBoolean(false);
    /** 跨轮次 Pending 游标（记录上一批最后一条消息 ID，用于显式排他下界推进，避免队头阻塞） */
    private volatile String pendingScanCursor;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("cudx-notify-stream-consumer-", 0).factory()
    );

    /**
     * 构造 Redis Stream 通知消费者。
     *
     * @param redisTemplate Redis 字符串模板
     * @param notifyService 站内信核心业务服务
     * @param objectMapper  Jackson 序列化器
     * @param properties    通知传输配置属性
     * @param appName       当前应用名（用于拼装唯一消费者名）
     */
    public NotifyStreamConsumer(
            StringRedisTemplate redisTemplate,
            NotifyService notifyService,
            ObjectMapper objectMapper,
            NotifyTransportProperties properties,
            @Value("${spring.application.name:cudx-notify-service}") String appName
    ) {
        this.redisTemplate = redisTemplate;
        this.notifyService = notifyService;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.consumerName = appName + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * 服务启动后拉起异步消费线程。
     */
    @PostConstruct
    public void start() {
        if (running.compareAndSet(false, true)) {
            executor.submit(this::consumeLoop);
        }
    }

    /**
     * 持续消费 Redis Stream 消息并确认 ACK，异常时自动退避重试避免忙等。
     */
    @SuppressWarnings("unchecked")
    private void consumeLoop() {
        String streamKey = properties.getStreamKey();
        String group = NotifyStreamConstants.CONSUMER_GROUP;
        ensureGroupExists(streamKey, group);

        log.info("已启动 Redis Stream 站内信消费者 [group={}，consumer={}，stream={}]",
                group, consumerName, streamKey);

        StreamReadOptions readOptions = StreamReadOptions.empty()
                .count(20)
                .block(Duration.ofSeconds(2));

        long backoffMs = INITIAL_BACKOFF_MS;
        long lastPendingScanAt = 0L;
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastPendingScanAt >= PENDING_RECLAIM_INTERVAL_MS) {
                    lastPendingScanAt = nowMs;
                    reclaimAndProcessPending(streamKey, group);
                }
                List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                        Consumer.from(group, consumerName),
                        readOptions,
                        StreamOffset.create(streamKey, ReadOffset.lastConsumed())
                );
                backoffMs = INITIAL_BACKOFF_MS;
                if (records == null || records.isEmpty()) {
                    continue;
                }
                for (MapRecord<String, Object, Object> record : records) {
                    handleRecord(streamKey, group, record);
                }
            } catch (Exception ex) {
                if (!running.get()) {
                    break;
                }
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                // 客户端可能将消费组错误包装成通用异常，重建失败时仍需退避。
                if (hasGroupError(ex, "NOGROUP") && ensureGroupExists(streamKey, group)) {
                    backoffMs = INITIAL_BACKOFF_MS;
                } else {
                    log.warn("Redis Stream 站内信消费异常，将在 {}ms 后退避重试：{}", backoffMs, msg);
                    sleepQuietly(backoffMs);
                    backoffMs = Math.min(backoffMs * 2, MAX_BACKOFF_MS);
                }
            }
        }
    }

    /**
     * 认领并重试消费组中空闲超时的未确认（Pending）消息；超过最大投递次数后转入死信流并确认，防止消息永久滞留。
     * <p>
     * 使用显式排他下界（{@code Range.Bound.exclusive(cursor)}）+ 无界上限跨批、跨轮推进扫描，
     * 防止前方未达空闲阈值或死信写入异常的记录阻塞后续可重试消息。
     *
     * @param streamKey Stream Key
     * @param group     消费组名
     */
    void reclaimAndProcessPending(String streamKey, String group) {
        for (int batchIndex = 0; batchIndex < MAX_PENDING_BATCHES_PER_ROUND; batchIndex++) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            String cursor = this.pendingScanCursor;
            Range<String> range = cursor == null
                    ? Range.unbounded()
                    : Range.from(Range.Bound.exclusive(cursor)).to(Range.Bound.unbounded());
            PendingMessages pendingMessages = redisTemplate.opsForStream()
                    .pending(streamKey, group, range, PENDING_BATCH_SIZE);
            if (pendingMessages == null || pendingMessages.isEmpty()) {
                this.pendingScanCursor = null;
                return;
            }
            int scanned = 0;
            String lastId = null;
            for (PendingMessage pending : pendingMessages) {
                scanned++;
                lastId = pending.getIdAsString();
                if (Thread.currentThread().isInterrupted()) {
                    this.pendingScanCursor = lastId;
                    return;
                }
                if (pending.getElapsedTimeSinceLastDelivery().compareTo(PENDING_MIN_IDLE) < 0) {
                    continue;
                }
                List<MapRecord<String, Object, Object>> claimed = redisTemplate.opsForStream()
                        .claim(streamKey, group, consumerName, PENDING_MIN_IDLE, pending.getId());
                if (claimed == null || claimed.isEmpty()) {
                    continue;
                }
                for (MapRecord<String, Object, Object> record : claimed) {
                    // 达到最大投递次数时转入死信队列并 ACK，避免毒丸消息持续占用 Pending 队列
                    if (pending.getTotalDeliveryCount() >= MAX_DELIVERY_ATTEMPTS) {
                        routeToDeadLetterAndAck(streamKey, group, record, pending.getTotalDeliveryCount());
                    } else {
                        handleRecord(streamKey, group, record);
                    }
                }
            }
            if (scanned < PENDING_BATCH_SIZE) {
                // 已到达 Pending 队尾，重置游标供下一轮从头扫描
                this.pendingScanCursor = null;
                return;
            }
            this.pendingScanCursor = lastId;
        }
    }

    /** 获取当前跨轮 Pending 扫描游标（用于同包测试断言）。 */
    String getPendingScanCursor() {
        return pendingScanCursor;
    }

    /**
     * 将持续失败的消息写入死信流并执行 ACK，避免阻塞消费组 Pending 队列。
     *
     * @param streamKey     原始 Stream Key
     * @param group         消费组名
     * @param record        失败消息记录
     * @param deliveryCount 累计投递次数
     */
    private void routeToDeadLetterAndAck(
            String streamKey,
            String group,
            MapRecord<String, Object, Object> record,
            long deliveryCount
    ) {
        try {
            Map<String, String> dlqBody = new LinkedHashMap<>();
            Object rawPayload = record.getValue().get(NotifyStreamConstants.PAYLOAD_FIELD);
            if (rawPayload != null) {
                dlqBody.put(NotifyStreamConstants.PAYLOAD_FIELD, String.valueOf(rawPayload));
            }
            dlqBody.put("originRecordId", record.getId().getValue());
            dlqBody.put("deliveryCount", String.valueOf(deliveryCount));
            dlqBody.put("consumer", consumerName);
            redisTemplate.opsForStream().add(streamKey + DLQ_STREAM_SUFFIX, dlqBody);
            redisTemplate.opsForStream().acknowledge(streamKey, group, record.getId());
            log.error("站内信 Stream 消息超过最大投递次数（{}），已路由至死信流并确认 ACK [id={}]",
                    deliveryCount, record.getId());
        } catch (Exception ex) {
            log.error("路由站内信 Stream 消息至死信流失败 [id={}]：{}",
                    record.getId(), ex.getMessage(), ex);
        }
    }

    /**
     * 处理单条 Stream 消息并执行 ACK。
     *
     * @param streamKey Stream Key
     * @param group     消费组名
     * @param record    拉取到的 Stream 记录
     */
    private void handleRecord(String streamKey, String group, MapRecord<String, Object, Object> record) {
        try {
            Object rawPayload = record.getValue().get(NotifyStreamConstants.PAYLOAD_FIELD);
            NoticeSendCommand command = rawPayload == null ? null
                    : readCommand(String.valueOf(rawPayload), streamKey, record.getId().getValue());
            if (command == null) {
                // 与反序列化异常保持一致，不确认空消息，等待重试及死信处理。
                log.warn("站内信消息缺少有效载荷，保留待重试记录 [id={}]", record.getId());
                return;
            }
            notifyService.persistAndDispatch(command);
            redisTemplate.opsForStream().acknowledge(streamKey, group, record.getId());
        } catch (Exception ex) {
            log.error("处理站内信 Stream 消息失败 [id={}]：{}", record.getId(), ex.getMessage(), ex);
        }
    }

    /**
     * 对缺少业务事件号的消息按流和记录编号去重，防止消费组重建或确认失败后重复入箱。
     *
     * @param payload 通知载荷
     * @param streamKey 来源流键
     * @param recordId 流记录编号
     * @return 通知命令，空载荷返回空值
     */
    private NoticeSendCommand readCommand(String payload, String streamKey, String recordId) {
        var node = objectMapper.readTree(payload);
        if (node instanceof ObjectNode body) {
            var eventId = body.path("bizEventId");
            if (eventId.isMissingNode() || eventId.isNull() || (eventId.isString() && eventId.asString().isBlank())) {
                // 使用固定长度的传输标识，相同内容的两次独立发送仍拥有不同的事件号。
                String source = streamKey + ":" + recordId;
                body.put("bizEventId", "stream:" + UUID.nameUUIDFromBytes(source.getBytes(StandardCharsets.UTF_8)));
            }
        }
        return objectMapper.treeToValue(node, NoticeSendCommand.class);
    }

    /**
     * 幂等创建 Redis Stream 与消费组（已存在则忽略 BUSYGROUP）。
     *
     * @param streamKey Stream Key
     * @param group     消费组名
     * @return 消费组已创建或已存在时返回真
     */
    private boolean ensureGroupExists(String streamKey, String group) {
        try {
            // 新组从最早保留的消息开始读取，已有组由服务端保留消费进度。
            redisTemplate.opsForStream().createGroup(streamKey, ReadOffset.from("0-0"), group);
            log.info("已创建 Redis Stream 消费组 [{}]，所属 Stream [{}]", group, streamKey);
            return true;
        } catch (Exception ex) {
            if (hasGroupError(ex, "BUSYGROUP")) {
                return true;
            }
            log.warn("创建通知消费组失败，消费组={}，原因={}", group, ex.getMessage());
            return false;
        }
    }

    /**
     * 识别客户端直接返回或包装在根异常中的消费组错误。
     *
     * @param ex 消费异常
     * @param code 服务端错误标识
     * @return 是否匹配错误标识
     */
    private boolean hasGroupError(Exception ex, String code) {
        String message = ex.getMessage();
        String cause = NestedExceptionUtils.getMostSpecificCause(ex).getMessage();
        return (message != null && message.contains(code)) || (cause != null && cause.contains(code));
    }

    /**
     * 静默休眠指定毫秒数用于异常退避。
     *
     * @param millis 休眠毫秒数
     */
    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 停机时优雅停止消费线程并释放资源。
     */
    @PreDestroy
    public void stop() {
        running.set(false);
        executor.shutdownNow();
    }
}
