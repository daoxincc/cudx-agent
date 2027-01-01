package com.cudx.cloud.notify.controller;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.notify.enums.NoticeTargetType;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.notify.dto.AdminSendNoticeRequest;
import com.cudx.cloud.notify.dto.NoticeInboxQuery;
import com.cudx.cloud.notify.enums.NotifyErrorCode;
import com.cudx.cloud.notify.push.NotifySseHub;
import com.cudx.cloud.notify.service.NotifyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 面向前端工作台的站内信收件箱与实时订阅控制器。
 */
@Tag(name = "站内信通知中心")
@RestController
@RequestMapping("/notify")
public class NotifyController {

    private final NotifyService notifyService;
    private final NoticeSender noticeSender;
    private final NotifySseHub sseHub;
    private final SystemAuthClient systemAuthClient;

    /**
     * 构造方法，注入站内信业务服务、异步发送门面、SSE 推送中心与系统用户客户端。
     *
     * @param notifyService    站内信核心业务服务
     * @param noticeSender     可插拔异步发送器（Redis Stream / MQ / HTTP）
     * @param sseHub           SSE 实时推送中心
     * @param systemAuthClient 系统内部用户客户端（用于全员广播展开收件人）
     */
    public NotifyController(
            NotifyService notifyService,
            NoticeSender noticeSender,
            NotifySseHub sseHub,
            SystemAuthClient systemAuthClient
    ) {
        this.notifyService = notifyService;
        this.noticeSender = noticeSender;
        this.sseHub = sseHub;
        this.systemAuthClient = systemAuthClient;
    }

    /**
     * 分页查询当前登录用户的站内信列表。
     *
     * @param query 分页与筛选条件
     * @return 站内信分页结果
     */
    @Operation(summary = "分页查询我的站内信")
    @GetMapping("/inbox")
    public R<PageResult<NoticeInboxItemVO>> pageInbox(@ModelAttribute NoticeInboxQuery query) {
        UserContext user = requireUser();
        return R.ok(notifyService.pageInbox(user.tenantId(), user.userId(), query));
    }

    /**
     * 查询当前登录用户的未读站内信数量。
     *
     * @return 未读数量映射
     */
    @Operation(summary = "查询我的未读站内信数量")
    @GetMapping("/unread-count")
    public R<Map<String, Long>> countUnread() {
        UserContext user = requireUser();
        long count = notifyService.countUnread(user.tenantId(), user.userId());
        return R.ok(Map.of("unreadCount", count));
    }

    /**
     * 将单条站内信标记为已读。
     *
     * @param recipientRecordId 收件记录主键 ID
     * @return 操作结果
     */
    @Operation(summary = "标记单条站内信为已读")
    @PostMapping("/{recipientRecordId}/read")
    public R<Void> markRead(@PathVariable("recipientRecordId") UUID recipientRecordId) {
        UserContext user = requireUser();
        notifyService.markRead(user.tenantId(), user.userId(), recipientRecordId);
        return R.ok();
    }

    /**
     * 将当前用户的全部未读站内信一键标记为已读。
     *
     * @return 本次标记已读数量
     */
    @Operation(summary = "全部标记为已读")
    @PostMapping("/read-all")
    public R<Map<String, Integer>> markAllRead() {
        UserContext user = requireUser();
        int updated = notifyService.markAllRead(user.tenantId(), user.userId());
        return R.ok(Map.of("updatedCount", updated));
    }

    /**
     * 软删除当前用户的单条站内信。
     *
     * @param recipientRecordId 收件记录主键 ID
     * @return 操作结果
     */
    @Operation(summary = "删除单条站内信")
    @DeleteMapping("/{recipientRecordId}")
    public R<Void> delete(@PathVariable("recipientRecordId") UUID recipientRecordId) {
        UserContext user = requireUser();
        notifyService.deleteRecipient(user.tenantId(), user.userId(), recipientRecordId);
        return R.ok();
    }

    /**
     * 管理员发送站内信（通过统一的 {@link NoticeSender} 投递至异步队列）。
     *
     * @param request 管理员发信请求体
     * @return 投递受理结果
     */
    @Operation(summary = "发送站内信（异步队列投递）")
    @RequirePermission("sys:notify:send")
    @PostMapping("/send")
    public R<Map<String, Object>> sendNotice(@RequestBody AdminSendNoticeRequest request) {
        UserContext user = requireUser();
        if (request == null || request.title() == null || request.title().isBlank()) {
            // 通知标题不能为空
            throw BusinessException.of(NotifyErrorCode.TITLE_REQUIRED);
        }
        List<String> targets = resolveRecipientIds(user, request);
        UUID activeOrgId = null;
        if (user.activeOrgId() != null && !user.activeOrgId().isBlank()) {
            try {
                activeOrgId = UUID.fromString(user.activeOrgId().trim());
            } catch (IllegalArgumentException ignored) {
                activeOrgId = null;
            }
        }
        NoticeSendCommand command = new NoticeSendCommand(
                user.tenantId(),
                activeOrgId,
                null,
                NoticeCategory.parseOrDefault(request.category()),
                NoticeLevel.parseOrDefault(request.level()),
                NoticeChannel.INBOX,
                request.title(),
                request.content(),
                targets,
                "MANUAL_ADMIN",
                null,
                request.linkUrl(),
                user.userId(),
                user.username(),
                Map.of()
        );
        noticeSender.send(command);
        return R.ok(Map.of("accepted", true, "recipientCount", targets.size()));
    }

    /**
     * 建立当前用户的站内信 SSE 实时推送长连接。
     *
     * @return SSE 发射器
     */
    @Operation(summary = "订阅站内信实时推送（SSE）")
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        UserContext user = requireUser();
        long unreadCount = notifyService.countUnread(user.tenantId(), user.userId());
        return sseHub.subscribe(user.tenantId(), user.userId(), unreadCount);
    }

    /**
     * 按发送范围解析实际目标收件人 ID 列表（支持指定用户与全员活跃用户）。
     *
     * @param user    当前操作人上下文
     * @param request 管理员发信请求体
     * @return 去重后的接收人 ID 列表
     */
    private List<String> resolveRecipientIds(UserContext user, AdminSendNoticeRequest request) {
        NoticeTargetType targetType = NoticeTargetType.fromString(request.targetType());
        if (targetType == NoticeTargetType.ALL) {
            R<List<String>> res = systemAuthClient.listActiveUserIds(user.tenantId());
            List<String> allIds = normalizeRecipientIds(res == null ? null : res.data());
            if (allIds.isEmpty()) {
                // 当前租户下暂无可接收通知的启用状态用户
                throw BusinessException.of(NotifyErrorCode.NO_ACTIVE_RECIPIENTS);
            }
            return allIds;
        }
        List<String> specified = normalizeRecipientIds(request.recipientIds());
        if (specified.isEmpty()) {
            // 请至少选择一位接收用户
            throw BusinessException.of(NotifyErrorCode.SELECT_AT_LEAST_ONE_RECIPIENT);
        }
        return specified;
    }

    /**
     * 全员与指定用户发送均先去除空白再去重，保持返回人数与投递名单一致。
     *
     * @param ids 原始收件人编号
     * @return 保留首次出现顺序的有效收件人编号
     */
    private List<String> normalizeRecipientIds(List<String> ids) {
        if (ids == null) {
            return List.of();
        }
        return ids.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    /**
     * 获取当前已认证用户上下文，未登录时抛出 401 异常。
     *
     * @return 当前用户上下文
     */
    private UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null || !user.isAuthenticated() || user.userId() == null) {
            // 未登录或登录已失效
            throw BusinessException.of(NotifyErrorCode.SESSION_EXPIRED);
        }
        return user;
    }
}
