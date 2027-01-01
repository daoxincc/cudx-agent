package com.cudx.cloud.notify.push;

import com.cudx.cloud.api.notify.NotifyStreamConstants;
import com.cudx.cloud.api.notify.config.NotifyTransportProperties;
import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.notify.dto.NoticePushEvent;
import com.cudx.cloud.notify.mq.NotifyStreamConsumer;
import com.cudx.cloud.notify.service.NotifyService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import org.springframework.test.util.ReflectionTestUtils;

import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NotifySseHub} 与 {@link NotifyStreamConsumer} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class NotifySseHubAndStreamConsumerTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private StreamOperations<String, Object, Object> streamOps;
    @Mock
    private NotifyService notifyService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("NotifySseHub 应支持多连接 FIFO 淘汰、定向推送、空事件安全忽略及销毁回收")
    void sseHub_subscribeEvictPushAndDestroy() throws Exception {
        var hub = new NotifySseHub();
        try (var construction = mockConstruction(SseEmitter.class)) {
            try {
                for (int i = 0; i < 10; i++) {
                    hub.subscribe("default", "u-1", i);
                }
                var other = hub.subscribe("other", "u-1", 0);
                hub.pushToUser(null);
                hub.pushToUser(new NoticePushEvent("default", null, 0L, null));
                hub.pushToUser(new NoticePushEvent("default", "offline-user", 1L, null));
                var item = new NoticeInboxItemVO(
                        UUID.randomUUID(), UUID.randomUUID(), NoticeCategory.SYSTEM, NoticeLevel.INFO,
                        "标题", "内容", null, null, null, "s1", "系统", false, null, Map.of(), null);
                var notice = new NoticePushEvent("default", "u-1", 1L, item);
                hub.pushToUser(notice);

                // 最旧两条连接在推送前已关闭，只收到连接事件；其他租户也不接收本次推送。
                assertEquals(11, construction.constructed().size());
                verify(other).send(any(SseEmitter.SseEventBuilder.class));
                for (int i = 0; i < 10; i++) {
                    var emitter = construction.constructed().get(i);
                    if (i < 2) {
                        verify(emitter).complete();
                        verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
                    } else {
                        verify(emitter, never()).complete();
                        var events = org.mockito.ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
                        verify(emitter, times(2)).send(events.capture());
                        assertTrue(events.getValue().build().stream().anyMatch(data -> notice.equals(data.getData())));
                    }
                }
            } finally {
                hub.destroy();
            }
            for (var emitter : construction.constructed()) {
                verify(emitter).complete();
            }
        }
    }

    @Test
    @DisplayName("NotifyStreamConsumer 应消费 Stream 消息、调用落库并确认 ACK，遇到 NOGROUP 自动重建组")
    @SuppressWarnings("unchecked")
    void streamConsumer_consumesValidRecordAndHandlesNoGroup() throws Exception {
        NotifyTransportProperties props = new NotifyTransportProperties();
        props.setStreamKey("cudx:notify:stream:test");

        NoticeSendCommand cmd = new NoticeSendCommand(
                "default", null, "evt-100", NoticeCategory.SYSTEM, NoticeLevel.INFO, NoticeChannel.INBOX,
                "异步通知", "正文", List.of("u-1"), null, null, null, null, null, Map.of());
        String payloadJson = objectMapper.writeValueAsString(cmd);
        MapRecord<String, Object, Object> validRecord = MapRecord.create(
                props.getStreamKey(), Map.<Object, Object>of(NotifyStreamConstants.PAYLOAD_FIELD, payloadJson))
                .withId(RecordId.of("1-0"));
        MapRecord<String, Object, Object> badRecord = MapRecord.create(
                props.getStreamKey(), Map.<Object, Object>of(NotifyStreamConstants.PAYLOAD_FIELD, "{not-json"))
                .withId(RecordId.of("2-0"));

        var missingPayload = MapRecord.create(props.getStreamKey(), Map.<Object, Object>of("other", "empty"))
                .withId(RecordId.of("3-0"));
        var nullPayload = MapRecord.create(props.getStreamKey(), Map.<Object, Object>of(NotifyStreamConstants.PAYLOAD_FIELD, "null"))
                .withId(RecordId.of("4-0"));
        CountDownLatch rebuilt = new CountDownLatch(1);
        AtomicInteger readCall = new AtomicInteger(0);

        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        when(streamOps.createGroup(anyString(), any(), anyString()))
                .thenThrow(new RuntimeException("BUSYGROUP Consumer Group name already exists"))
                .thenAnswer(inv -> {
                    rebuilt.countDown();
                    return "OK";
                });
        when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
                .thenAnswer(inv -> {
                    int n = readCall.incrementAndGet();
                    if (n == 1) {
                        return List.of(validRecord, badRecord, missingPayload, nullPayload);
                    }
                    if (n == 2) {
                        throw new RuntimeException("NOGROUP No such key");
                    }
                    Thread.sleep(50);
                    return List.of();
                });

        NotifyStreamConsumer consumer = new NotifyStreamConsumer(
                redisTemplate, notifyService, objectMapper, props, "cudx-notify-test");
        try {
            consumer.start();
            assertTrue(rebuilt.await(5, TimeUnit.SECONDS), "缺失消费组后应重建成功");
            String key = props.getStreamKey();
            String group = NotifyStreamConstants.CONSUMER_GROUP;
            verify(streamOps, times(2)).createGroup(eq(key), any(), eq(group));
            var order = inOrder(notifyService, streamOps);
            order.verify(notifyService).persistAndDispatch(cmd);
            order.verify(streamOps).acknowledge(key, group, validRecord.getId());
            verify(notifyService).persistAndDispatch(any());
            verify(streamOps).acknowledge(key, group, validRecord.getId());
            for (var invalid : List.of(badRecord, missingPayload, nullPayload)) {
                verify(streamOps, never()).acknowledge(key, group, invalid.getId());
            }
        } finally {
            consumer.stop();
        }
    }

    /** 模拟客户端关闭后下一次心跳，验证只清理故障连接和空队列。 */
    @Test
    @SuppressWarnings("unchecked")
    void heartbeatPrunesOnlyClosedConnections() {
        var hub = new NotifySseHub();
        try {
            var first = hub.subscribe("tenant-a", "alice", 1);
            var second = hub.subscribe("tenant-a", "alice", 2);
            var other = hub.subscribe("tenant-b", "alice", 3);
            var queues = (Map<String, Deque<SseEmitter>>) ReflectionTestUtils.getField(hub, "userEmitters");
            assertNotNull(queues);
            first.complete();
            ReflectionTestUtils.invokeMethod(hub, "sendHeartbeat");
            assertEquals(List.of(second), List.copyOf(queues.get("tenant-a:alice")));
            assertEquals(List.of(other), List.copyOf(queues.get("tenant-b:alice")));

            second.complete();
            hub.pushToUser(new NoticePushEvent("tenant-a", "alice", 4L, null));
            assertEquals(1, queues.size());
            assertTrue(queues.containsKey("tenant-b:alice"));
            other.complete();
            ReflectionTestUtils.invokeMethod(hub, "sendHeartbeat");
            assertTrue(queues.isEmpty());
        } finally {
            hub.destroy();
        }
    }
}
