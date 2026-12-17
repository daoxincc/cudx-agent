package com.cudx.cloud.notify.controller.internal;

import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.notify.service.NotifyService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 内部微服务通知接口控制器（仅限内网 {@code @HttpExchange} 调用，网关已禁止外部访问 {@code /api/v1/notify/internal/**}）。
 */
@Hidden
@RestController
@RequestMapping("/api/v1/notify/internal")
public class NotifyInternalController {

    private final NotifyService notifyService;

    /**
     * 构造方法，注入站内信业务服务。
     *
     * @param notifyService 站内信核心业务服务
     */
    public NotifyInternalController(NotifyService notifyService) {
        this.notifyService = notifyService;
    }

    /**
     * 内部同步发送站内信并返回消息主表主键 ID。
     *
     * @param command 通知发送命令
     * @return 消息主表主键 ID
     */
    @PostMapping("/send")
    public R<UUID> sendSync(@RequestBody NoticeSendCommand command) {
        return R.ok(notifyService.persistAndDispatch(command));
    }

    /**
     * 内部查询指定用户的未读站内信数量。
     *
     * @param userId   用户 ID
     * @param tenantId 租户标识（可选）
     * @return 未读条数
     */
    @GetMapping("/unread-count/{userId}")
    public R<Long> countUnread(
            @PathVariable("userId") String userId,
            @RequestParam(value = "tenantId", required = false) String tenantId
    ) {
        return R.ok(notifyService.countUnread(tenantId, userId));
    }
}
