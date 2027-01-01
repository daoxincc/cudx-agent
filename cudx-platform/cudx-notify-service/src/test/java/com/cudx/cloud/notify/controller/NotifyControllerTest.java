package com.cudx.cloud.notify.controller;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.notify.controller.internal.NotifyInternalController;
import com.cudx.cloud.notify.dto.AdminSendNoticeRequest;
import com.cudx.cloud.notify.dto.NoticeInboxQuery;
import com.cudx.cloud.notify.enums.NotifyErrorCode;
import com.cudx.cloud.notify.push.NotifySseHub;
import com.cudx.cloud.notify.service.NotifyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link NotifyController} 与 {@link NotifyInternalController} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class NotifyControllerTest {

    @Mock
    private NotifyService notifyService;
    @Mock
    private NoticeSender noticeSender;
    @Mock
    private NotifySseHub sseHub;
    @Mock
    private SystemAuthClient systemAuthClient;

    private NotifyController controller;
    private NotifyInternalController internalController;

    @BeforeEach
    void setUp() {
        controller = new NotifyController(notifyService, noticeSender, sseHub, systemAuthClient);
        internalController = new NotifyInternalController(notifyService);
        UserContextHolder.set(new UserContext(
                "u-1", "admin", "default", Set.of("ADMIN"), Set.of("*"),
                true, UUID.randomUUID().toString(), "ORG1", DataScopeType.ALL, Set.of()));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("收件箱查询、未读统计、已读标记、删除及 SSE 订阅应正确透传当前用户上下文")
    void inboxAndStreamEndpoints() {
        when(notifyService.pageInbox(any(), any(), any())).thenReturn(PageResult.of(List.<NoticeInboxItemVO>of(), 0L, 1, 20));
        assertEquals(0L, controller.pageInbox(new NoticeInboxQuery()).data().total());

        when(notifyService.countUnread("default", "u-1")).thenReturn(7L);
        assertEquals(7L, controller.countUnread().data().get("unreadCount"));

        UUID recId = UUID.randomUUID();
        controller.markRead(recId);
        verify(notifyService).markRead("default", "u-1", recId);

        when(notifyService.markAllRead("default", "u-1")).thenReturn(5);
        assertEquals(5, controller.markAllRead().data().get("updatedCount"));

        controller.delete(recId);
        verify(notifyService).deleteRecipient("default", "u-1", recId);

        when(sseHub.subscribe("default", "u-1", 7L)).thenReturn(new SseEmitter());
        assertNotNull(controller.stream());

        // 未登录抛出 401
        UserContextHolder.clear();
        BusinessException unauth = assertThrows(BusinessException.class, () -> controller.countUnread());
        assertEquals(401, unauth.getCode());
    }

    @Test
    @DisplayName("管理员发信应支持指定用户与全员广播，并校验空标题与空接收人")
    void sendNotice_userAndAllTargets() {
        assertThrows(BusinessException.class, () -> controller.sendNotice(
                new AdminSendNoticeRequest("", "body", "SYSTEM", "INFO", null, "USER", List.of("u2"))));
        assertThrows(BusinessException.class, () -> controller.sendNotice(
                new AdminSendNoticeRequest("title", "body", "SYSTEM", "INFO", null, "USER", List.of(" "))));

        Map<String, Object> userRes = controller.sendNotice(new AdminSendNoticeRequest(
                "公告", "正文", "SYSTEM", "INFO", "/home", "USER", List.of("u2", "u3", "u2"))).data();
        assertEquals(true, userRes.get("accepted"));
        assertEquals(2, userRes.get("recipientCount"));
        verify(noticeSender).send(any(NoticeSendCommand.class));

        when(systemAuthClient.listActiveUserIds("default")).thenReturn(R.ok(List.of("u1", "u2", "u3")));
        Map<String, Object> allRes = controller.sendNotice(new AdminSendNoticeRequest(
                "全员通知", "正文", "SYSTEM", "WARNING", null, "ALL", null)).data();
        assertEquals(3, allRes.get("recipientCount"));

        when(systemAuthClient.listActiveUserIds("default")).thenReturn(R.ok(List.of()));
        assertThrows(BusinessException.class, () -> controller.sendNotice(
                new AdminSendNoticeRequest("全员通知", "正文", "SYSTEM", "INFO", null, "ALL", null)));
    }

    @Test
    @DisplayName("内部控制器应正确转发同步发信与未读数查询")
    void internalController_endpoints() {
        UUID msgId = UUID.randomUUID();
        NoticeSendCommand cmd = new NoticeSendCommand(
                "default", null, null, NoticeCategory.SYSTEM, NoticeLevel.INFO, NoticeChannel.INBOX,
                "t", "c", List.of("u1"), null, null, null, null, null, Map.of());
        when(notifyService.persistAndDispatch(cmd)).thenReturn(msgId);
        assertEquals(msgId, internalController.sendSync(cmd).data());

        when(notifyService.countUnread("default", "u1")).thenReturn(2L);
        assertEquals(2L, internalController.countUnread("u1", "default").data());
    }

    /** 无会话和空白用户均不能查询或订阅消息。 */
    @Test
    void unauthenticatedRequestsDoNotReadOrSubscribe() {
        UserContextHolder.clear();
        var read = assertThrows(BusinessException.class, controller::countUnread);
        assertEquals(NotifyErrorCode.SESSION_EXPIRED.messageCode(), read.getMessageCode());
        UserContextHolder.set(new UserContext(" ", "guest", "default", Set.of(), Set.of(),
                false, null, null, DataScopeType.ALL, Set.of()));
        var subscribe = assertThrows(BusinessException.class, controller::stream);
        assertEquals(NotifyErrorCode.SESSION_EXPIRED.messageCode(), subscribe.getMessageCode());
        verifyNoInteractions(notifyService, sseHub);
    }

    /** 缺少请求、标题或指定收件人时不应发信或查询全员名单。 */
    @Test
    void missingFieldsDoNotDispatch() {
        var empty = assertThrows(BusinessException.class, () -> controller.sendNotice(null));
        assertEquals(NotifyErrorCode.TITLE_REQUIRED.messageCode(), empty.getMessageCode());
        var title = assertThrows(BusinessException.class, () -> controller.sendNotice(
                new AdminSendNoticeRequest(null, "正文", "SYSTEM", "INFO", null, "ALL", null)));
        assertEquals(NotifyErrorCode.TITLE_REQUIRED.messageCode(), title.getMessageCode());
        var recipients = assertThrows(BusinessException.class, () -> controller.sendNotice(
                new AdminSendNoticeRequest("提醒", "正文", "SYSTEM", "INFO", null, "USER", null)));
        assertEquals(NotifyErrorCode.SELECT_AT_LEAST_ONE_RECIPIENT.messageCode(), recipients.getMessageCode());
        verifyNoInteractions(noticeSender, systemAuthClient);
    }

    /** 全员名单无响应或响应无数据时禁止发送。 */
    @Test
    void absentDirectoryDataRejectsBroadcast() {
        var request = new AdminSendNoticeRequest("公告", "正文", "SYSTEM", "INFO", null, "ALL", null);
        when(systemAuthClient.listActiveUserIds("default")).thenReturn(null, R.<List<String>>ok(null));
        var missing = assertThrows(BusinessException.class, () -> controller.sendNotice(request));
        var empty = assertThrows(BusinessException.class, () -> controller.sendNotice(request));
        assertEquals(NotifyErrorCode.NO_ACTIVE_RECIPIENTS.messageCode(), missing.getMessageCode());
        assertEquals(NotifyErrorCode.NO_ACTIVE_RECIPIENTS.messageCode(), empty.getMessageCode());
        verifyNoInteractions(noticeSender);
    }

    /** 全员发送计数与实际投递的去重收件人应一致。 */
    @Test
    void broadcastCountsOnlyDistinctNormalizedRecipients() {
        when(systemAuthClient.listActiveUserIds("default"))
                .thenReturn(R.ok(Arrays.asList(null, " alice ", " ", "alice", "bob")));
        var result = controller.sendNotice(
                new AdminSendNoticeRequest("公告", "正文", "SYSTEM", "INFO", null, "ALL", null));
        var sent = ArgumentCaptor.forClass(NoticeSendCommand.class);
        verify(noticeSender).send(sent.capture());
        assertEquals(List.of("alice", "bob"), sent.getValue().recipientIds());
        assertEquals(2, result.data().get("recipientCount"));
    }
}
