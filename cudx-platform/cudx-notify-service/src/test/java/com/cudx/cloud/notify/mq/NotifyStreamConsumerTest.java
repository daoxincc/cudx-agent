package com.cudx.cloud.notify.mq;

import com.cudx.cloud.api.notify.NotifyStreamConstants;
import com.cudx.cloud.api.notify.config.NotifyTransportProperties;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.notify.service.NotifyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

import static org.awaitility.Awaitility.await;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NotifyStreamConsumer} Pending 游标跨轮推进与死信容错测试（覆盖 MSG-03）。
 */
@ExtendWith(MockitoExtension.class)
class NotifyStreamConsumerTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private StreamOperations<String, Object, Object> streamOps;
    @Mock
    private NotifyService notifyService;

    private NotifyStreamConsumer consumer;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForStream()).thenReturn(streamOps);
        NotifyTransportProperties props = new NotifyTransportProperties();
        consumer = new NotifyStreamConsumer(redisTemplate, notifyService, new ObjectMapper(), props, "cudx-notify-service");
    }

    @Test
    void shouldAdvanceCursorAcrossRoundsWithExclusiveLowerBoundAndReachItem206() {
        // 构造 206 条 Pending：前 205 条未达空闲阈值（5s），第 206 条已空闲 60s
        List<PendingMessage> all = new ArrayList<>();
        for (int i = 1; i <= 206; i++) {
            Duration idle = i == 206 ? Duration.ofSeconds(60) : Duration.ofSeconds(5);
            all.add(new PendingMessage(RecordId.of(i + "-0"), Consumer.from("g1", "c-old"), idle, 1L));
        }

        List<Range<String>> observedRanges = new ArrayList<>();
        when(streamOps.pending(eq("stream:notice"), eq("g1"), any(Range.class), eq(20L)))
                .thenAnswer(inv -> {
                    Range<String> range = inv.getArgument(2);
                    observedRanges.add(range);
                    int startIdx = 0;
                    if (range.getLowerBound().isBounded()) {
                        assertFalse(range.getLowerBound().isInclusive(), "下界必须为显式排他下界");
                        String lower = range.getLowerBound().getValue().orElseThrow();
                        int lowerNum = Integer.parseInt(lower.split("-")[0]);
                        startIdx = lowerNum; // 1-indexed 下标，排他即从 lowerNum+1 开始
                    }
                    int endIdx = Math.min(all.size(), startIdx + 20);
                    List<PendingMessage> slice = startIdx >= all.size() ? List.of() : all.subList(startIdx, endIdx);
                    return new PendingMessages("g1", slice);
                });

        MapRecord<String, Object, Object> record206 = StreamRecords.mapBacked(Map.<Object, Object>of(
                NotifyStreamConstants.PAYLOAD_FIELD,
                "{\"tenantId\":\"default\",\"title\":\"retry\",\"recipientIds\":[\"u1\"],\"category\":\"SYSTEM\",\"level\":\"INFO\",\"channel\":\"INBOX\"}"
        )).withStreamKey("stream:notice").withId(RecordId.of("206-0"));

        when(streamOps.claim(eq("stream:notice"), eq("g1"), anyString(), any(Duration.class), eq(RecordId.of("206-0"))))
                .thenReturn(List.of(record206));

        // 第 1 轮最多扫 10 批（200 条），游标推进至 200-0
        consumer.reclaimAndProcessPending("stream:notice", "g1");
        assertEquals("200-0", consumer.getPendingScanCursor());

        // 第 2 轮从排他下界 (200-0, +) 继续，命中第 206 条并重置游标为 null
        consumer.reclaimAndProcessPending("stream:notice", "g1");
        assertNull(consumer.getPendingScanCursor(), "扫至队尾后应重置游标");
        verify(notifyService, times(1)).persistAndDispatch(any(NoticeSendCommand.class));
        assertTrue(observedRanges.size() >= 11);
    }

    @Test
    void shouldResetCursorWhenExactPageFollowedByEmptyPageAndContinueAfterDlqError() {
        // 恰好 20 条满页：第 1 条超最大重试且写死信抛错，第 2 条正常重试；下一页返回空
        List<PendingMessage> page1 = new ArrayList<>();
        page1.add(new PendingMessage(RecordId.of("1-0"), Consumer.from("g1", "c-old"), Duration.ofSeconds(60), 6L));
        page1.add(new PendingMessage(RecordId.of("2-0"), Consumer.from("g1", "c-old"), Duration.ofSeconds(60), 1L));
        for (int i = 3; i <= 20; i++) {
            page1.add(new PendingMessage(RecordId.of(i + "-0"), Consumer.from("g1", "c-old"), Duration.ofSeconds(5), 1L));
        }

        when(streamOps.pending(eq("stream:notice"), eq("g1"), any(Range.class), eq(20L)))
                .thenReturn(new PendingMessages("g1", page1))
                .thenReturn(new PendingMessages("g1", List.of()));

        MapRecord<String, Object, Object> rec1 = StreamRecords.mapBacked(Map.<Object, Object>of(NotifyStreamConstants.PAYLOAD_FIELD, "{}"))
                .withStreamKey("stream:notice").withId(RecordId.of("1-0"));
        MapRecord<String, Object, Object> rec2 = StreamRecords.mapBacked(Map.<Object, Object>of(
                NotifyStreamConstants.PAYLOAD_FIELD,
                "{\"tenantId\":\"default\",\"title\":\"ok\",\"recipientIds\":[\"u1\"],\"category\":\"SYSTEM\",\"level\":\"INFO\",\"channel\":\"INBOX\"}"
        )).withStreamKey("stream:notice").withId(RecordId.of("2-0"));

        when(streamOps.claim(eq("stream:notice"), eq("g1"), anyString(), any(Duration.class), eq(RecordId.of("1-0"))))
                .thenReturn(List.of(rec1));
        when(streamOps.claim(eq("stream:notice"), eq("g1"), anyString(), any(Duration.class), eq(RecordId.of("2-0"))))
                .thenReturn(List.of(rec2));
        when(streamOps.add(eq("stream:notice:dlq"), any(Map.class)))
                .thenThrow(new RuntimeException("dlq write failed"));

        consumer.reclaimAndProcessPending("stream:notice", "g1");

        // 单条死信失败不中断本轮后续第 2 条重试，且满页后遇到空页游标已重置为 null
        verify(notifyService, times(1)).persistAndDispatch(any(NoticeSendCommand.class));
        verify(streamOps, never()).acknowledge("stream:notice", "g1", rec1.getId());
        verify(streamOps).acknowledge("stream:notice", "g1", rec2.getId());
        assertNull(consumer.getPendingScanCursor());
    }

    /** 消费组首次建立前和消费者停机期间入队的通知都必须送达，重启不得重放已确认通知。 */
    @Test
    @EnabledIfSystemProperty(named = "cudx.redis.test.port", matches = "[0-9]+")
    void consumersResumeFromRetainedBacklog() {
        withTestStream((redis, props) -> {
            consumeQueuedNotice(redis, props, "first");
            consumeQueuedNotice(redis, props, "second");
            verify(notifyService, times(2)).persistAndDispatch(any(NoticeSendCommand.class));
        });
    }

    /** 消费期间流被清除并重新写入时，消费组应自动重建并处理新消息。 */
    @Test
    @EnabledIfSystemProperty(named = "cudx.redis.test.port", matches = "[0-9]+")
    void missingGroupIsRecreatedWhileRunning() {
        withTestStream((redis, props) -> {
            var worker = new NotifyStreamConsumer(redis, notifyService, new ObjectMapper(), props, "recovery");
            String key = props.getStreamKey();
            var stream = redis.opsForStream();
            try {
                var before = enqueue(redis, key, "before");
                worker.start();
                verify(notifyService, timeout(5000)).persistAndDispatch(before);
                await().atMost(Duration.ofSeconds(5)).until(() ->
                        stream.pending(key, NotifyStreamConstants.CONSUMER_GROUP).getTotalPendingMessages() == 0);
                assertTrue(redis.delete(key));
                var after = enqueue(redis, key, "after");
                verify(notifyService, timeout(12000)).persistAndDispatch(after);
                await().atMost(Duration.ofSeconds(5)).until(() ->
                        stream.pending(key, NotifyStreamConstants.CONSUMER_GROUP).getTotalPendingMessages() == 0);
            } finally {
                worker.stop();
            }
        });
    }

    /**
     * 为消费测试创建独立连接与随机流并清理。
     *
     * @param scenario 消费场景
     */
    private void withTestStream(BiConsumer<StringRedisTemplate, NotifyTransportProperties> scenario) {
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.getInteger("cudx.redis.test.port"));
        factory.afterPropertiesSet();
        var redis = new StringRedisTemplate(factory);
        var props = new NotifyTransportProperties();
        props.setStreamKey("cudx:notify:test:" + UUID.randomUUID());
        try {
            scenario.accept(redis, props);
        } finally {
            redis.delete(props.getStreamKey());
            factory.destroy();
        }
    }

    /**
     * 先写入消息，再启动一个新消费实例，等待业务处理与消费确认。
     *
     * @param redis 隔离测试连接
     * @param props 随机测试流配置
     * @param eventId 业务事件号
     */
    private void consumeQueuedNotice(StringRedisTemplate redis, NotifyTransportProperties props, String eventId) {
        String key = props.getStreamKey();
        var command = enqueue(redis, key, eventId);
        var worker = new NotifyStreamConsumer(redis, notifyService, new ObjectMapper(), props, "test");
        try {
            worker.start();
            verify(notifyService, timeout(5000)).persistAndDispatch(command);
            await().atMost(Duration.ofSeconds(5)).until(() -> redis.opsForStream()
                    .pending(key, NotifyStreamConstants.CONSUMER_GROUP).getTotalPendingMessages() == 0);
        } finally {
            worker.stop();
        }
    }

    /**
     * 向隔离流写入有效通知。
     *
     * @param redis 隔离测试连接
     * @param key 流键
     * @param eventId 业务事件号
     * @return 入队的通知命令
     */
    private NoticeSendCommand enqueue(StringRedisTemplate redis, String key, String eventId) {
        var mapper = new ObjectMapper();
        var command = new NoticeSendCommand("default", null, eventId, null, null, null, "通知", "内容",
                List.of("u1"), null, null, null, null, null, null);
        redis.opsForStream().add(key, Map.of(NotifyStreamConstants.PAYLOAD_FIELD, mapper.writeValueAsString(command)));
        return command;
    }
}
