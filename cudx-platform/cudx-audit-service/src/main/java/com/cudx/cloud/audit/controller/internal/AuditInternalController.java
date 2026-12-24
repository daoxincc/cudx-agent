package com.cudx.cloud.audit.controller.internal;

import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.dto.DataChangeAuditRequest;
import com.cudx.cloud.api.audit.dto.LoginAuditEventRequest;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.api.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 内部微服务审计上报接口（仅 Append-Only 追加写入）。
 */
@Tag(name = "审计上报（内部）")
@RestController
@RequestMapping("/audit/internal")
public class AuditInternalController {

    private final AuditService auditService;

    /**
     * 构造内部审计上报控制器。
     *
     * @param auditService 审计业务服务
     */
    public AuditInternalController(AuditService auditService) {
        this.auditService = auditService;
    }

    /**
     * 追加写入数据变更审计记录。
     *
     * @param request 数据变更审计上报请求
     * @return 新建审计记录 ID
     */
    @Operation(summary = "追加写入数据变更审计")
    @PostMapping("/data-changes")
    public R<UUID> recordDataChange(@RequestBody DataChangeAuditRequest request) {
        return R.ok(auditService.recordDataChange(request));
    }

    /**
     * 追加写入 Agent 全链路审计事件。
     *
     * @param request Agent 审计事件上报请求
     * @return 新建审计记录 ID
     */
    @Operation(summary = "追加写入 Agent 审计事件")
    @PostMapping("/agent-events")
    public R<UUID> recordAgentEvent(@RequestBody AgentAuditEventRequest request) {
        return R.ok(auditService.recordAgentEvent(request));
    }

    /**
     * 追加写入用户登录/登出/切换组织审计日志。
     *
     * @param request 登录审计事件上报请求
     * @return 新建登录审计记录 ID
     */
    @Operation(summary = "追加写入登录审计事件")
    @PostMapping("/login-events")
    public R<UUID> recordLoginEvent(@RequestBody LoginAuditEventRequest request) {
        return R.ok(auditService.recordLoginEvent(request));
    }
}
