package com.cudx.cloud.notify.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.notify.NotifyStreamConstants;
import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.notify.dto.NoticeInboxQuery;
import com.cudx.cloud.notify.dto.NoticePushEvent;
import com.cudx.cloud.notify.entity.NotifyMessageEntity;
import com.cudx.cloud.notify.entity.NotifyRecipientEntity;
import com.cudx.cloud.notify.mapper.NotifyMessageMapper;
import com.cudx.cloud.notify.mapper.NotifyRecipientMapper;
import com.cudx.cloud.notify.push.NotifySseHub;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NotifyServiceImpl} 站内信核心服务单元测试。
 */
@ExtendWith(MockitoExtension.class)
class NotifyServiceImplTest {

    @Mock
    private NotifyMessageMapper messageMapper;
    @Mock
    private NotifyRecipientMapper recipientMapper;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private NotifySseHub sseHub;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private NotifyServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), NotifyMessageEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), NotifyRecipientEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new NotifyServiceImpl(messageMapper, recipientMapper, redisTemplate, sseHub, objectMapper);
    }

    @Test
    @DisplayName("发送站内信应校验必填项、支持 bizEventId 幂等防重并在 Redis 异常时降级本地 SSE 推送")
    void persistAndDispatch_idempotencyAndRedisFallback() {
        assertThrows(BusinessException.class, () -> service.persistAndDispatch(null));
        assertThrows(BusinessException.class, () -> service.persistAndDispatch(
                new NoticeSendCommand("default", null, null, NoticeCategory.SYSTEM, NoticeLevel.INFO,
                        NoticeChannel.INBOX, "标题", "内容", List.of(" "), null, null, null, null, null, null)));

        // bizEventId 幂等命中
        UUID existedId = UUID.randomUUID();
        NotifyMessageEntity existed = new NotifyMessageEntity();
        existed.setId(existedId);
        Page<NotifyMessageEntity> hitPage = new Page<>(1, 1);
        hitPage.setRecords(List.of(existed));
        when(messageMapper.selectPage(any(), any())).thenReturn(hitPage);

        NoticeSendCommand dupCmd = new NoticeSendCommand(
                "default", null, "evt-1", NoticeCategory.SYSTEM, NoticeLevel.INFO, NoticeChannel.INBOX,
                "系统升级", "今晚维护", List.of("u1"), null, null, null, null, null, Map.of("k", "v"));
        assertEquals(existedId, service.persistAndDispatch(dupCmd));
        verify(messageMapper, never()).insert(any(NotifyMessageEntity.class));

        // 正常落库（多接收人去重）+ Redis Pub/Sub 推送
        Page<NotifyMessageEntity> emptyPage = new Page<>(1, 1);
        emptyPage.setRecords(List.of());
        when(messageMapper.selectPage(any(), any())).thenReturn(emptyPage);
        when(messageMapper.insertIgnoreConflict(any(NotifyMessageEntity.class))).thenReturn(1);
        when(recipientMapper.selectCount(any())).thenReturn(3L);

        NoticeSendCommand cmd = new NoticeSendCommand(
                "default", UUID.randomUUID(), "evt-2", NoticeCategory.SYSTEM, NoticeLevel.WARNING, NoticeChannel.INBOX,
                "审批提醒", "请处理工单", List.of("u1", "u2", "u1", " "), "WF", "w1", "/wf/1", "admin", "管理员", Map.of("step", 1));
        UUID msgId = service.persistAndDispatch(cmd);
        assertNotNull(msgId);
        verify(messageMapper).insertIgnoreConflict(any(NotifyMessageEntity.class));
        verify(recipientMapper, times(2)).insert(any(NotifyRecipientEntity.class));
        verify(redisTemplate, times(2)).convertAndSend(eq(NotifyStreamConstants.PUSH_TOPIC), anyString());

        // Redis 失败时降级本地 SSE
        doThrow(new RuntimeException("redis down")).when(redisTemplate).convertAndSend(anyString(), anyString());
        NoticeSendCommand fallbackCmd = new NoticeSendCommand(
                null, null, null, NoticeCategory.SYSTEM, NoticeLevel.INFO, NoticeChannel.INBOX,
                "降级测试", "内容", List.of("u1"), null, null, null, null, null, Map.of());
        service.persistAndDispatch(fallbackCmd);
        verify(sseHub).pushToUser(any(NoticePushEvent.class));
    }

    @Test
    @DisplayName("收件箱分页查询应支持分类/关键字/未读筛选及 extraJson 异常兜底")
    void pageInbox_filtersAndAssemblesVOs() {
        // 分类筛选无匹配消息直接返回空分页
        NoticeInboxQuery filterQuery = new NoticeInboxQuery();
        filterQuery.setCategory("WORKFLOW");
        filterQuery.setKeyword("不存在");
        filterQuery.setOnlyUnread(true);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        PageResult<NoticeInboxItemVO> emptyRes = service.pageInbox("default", "u1", filterQuery);
        assertEquals(0L, emptyRes.total());

        // 正常命中 + 非法 extraJson 安全兜底
        UUID msgId = UUID.randomUUID();
        NotifyMessageEntity msg = new NotifyMessageEntity();
        msg.setId(msgId);
        msg.setCategory("WORKFLOW");
        msg.setLevel("INFO");
        msg.setTitle("审批单 #1");
        msg.setContent("请尽快审批");
        msg.setExtraJson("{bad-json");
        msg.setCreatedAt(OffsetDateTime.now());

        NotifyRecipientEntity rec = new NotifyRecipientEntity();
        rec.setId(UUID.randomUUID());
        rec.setMessageId(msgId);
        rec.setRecipientId("u1");
        rec.setRead(false);
        rec.setDeleted(false);

        when(messageMapper.selectList(any())).thenReturn(List.of(msg));
        Page<NotifyRecipientEntity> recPage = new Page<>(1, 20);
        recPage.setRecords(List.of(rec));
        recPage.setTotal(1L);
        when(recipientMapper.selectPage(any(), any())).thenReturn(recPage);
        when(messageMapper.selectByIds(any())).thenReturn(List.of(msg));

        PageResult<NoticeInboxItemVO> res = service.pageInbox("default", "u1", filterQuery);
        assertEquals(1L, res.total());
        assertEquals("审批单 #1", res.records().getFirst().title());
        assertTrue(res.records().getFirst().extra().isEmpty());

        // 收件箱无记录场景
        Page<NotifyRecipientEntity> emptyRecPage = new Page<>(1, 20);
        emptyRecPage.setRecords(List.of());
        emptyRecPage.setTotal(0L);
        when(recipientMapper.selectPage(any(), any())).thenReturn(emptyRecPage);
        assertTrue(service.pageInbox(null, "u1", null).records().isEmpty());
    }

    @Test
    @DisplayName("未读计数、单条已读、全部已读与软删除应正确调用底层 Mapper")
    void readAndDeleteOperations() {
        when(recipientMapper.selectCount(any())).thenReturn(5L, (Long) null);
        assertEquals(5L, service.countUnread("default", "u1"));
        assertEquals(0L, service.countUnread("default", "u1"));

        service.markRead("default", "u1", UUID.randomUUID());
        when(recipientMapper.update(any())).thenReturn(4);
        assertEquals(4, service.markAllRead("default", "u1"));
        service.deleteRecipient("default", "u1", UUID.randomUUID());
        verify(recipientMapper, times(3)).update(any());
    }
}
