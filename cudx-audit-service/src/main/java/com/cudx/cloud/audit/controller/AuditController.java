package com.cudx.cloud.audit.controller;

import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 审计中心只读查询、防篡改校验、实时告警处置与合规导出接口（不提供任何审计日志修改或删除能力）。
 */
@Tag(name = "审计中心")
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    public record HandleAlertRequest(String status, String comment) {}

    public record RunArchiveRequest(Integer retentionDays) {}

    @Operation(summary = "审计统计看板概览")
    @RequirePermission("menu:audit:overview")
    @GetMapping("/dashboard")
    public R<AuditService.DashboardStats> dashboard() {
        return R.ok(auditService.getDashboardStats());
    }

    @Operation(summary = "分页查询数据变更审计日志")
    @RequirePermission("menu:audit:data-changes")
    @GetMapping("/data-changes")
    public R<PageResult<AuditService.DataChangeView>> listDataChanges(
            @RequestParam(required = false) String bizModule,
            @RequestParam(required = false) String bizTable,
            @RequestParam(required = false) String bizId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actorType,
            @RequestParam(required = false) String actorName,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime endTime,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return R.ok(auditService.queryDataChanges(
                bizModule, bizTable, bizId, action, actorType, actorName, traceId, startTime, endTime, pageNum, pageSize));
    }

    @Operation(summary = "分页查询 Agent 专属审计轨迹")
    @RequirePermission("menu:audit:agent-traces")
    @GetMapping("/agent-traces")
    public R<PageResult<AuditService.AgentTraceView>> listAgentTraces(
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) String stepType,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) String modelName,
            @RequestParam(required = false) String actorName,
            @RequestParam(required = false) Boolean blocked,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime endTime,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return R.ok(auditService.queryAgentTraces(
                sessionId, traceId, stepType, riskLevel, modelName, actorName, blocked, startTime, endTime, pageNum, pageSize));
    }

    @Operation(summary = "按会话查询 Agent 全链路时间轴")
    @RequirePermission("menu:audit:agent-traces")
    @GetMapping("/agent-traces/session/{sessionId}")
    public R<List<AuditService.AgentTraceView>> sessionTimeline(@PathVariable String sessionId) {
        return R.ok(auditService.getSessionTimeline(sessionId));
    }

    @Operation(summary = "防篡改哈希链完整性校验")
    @RequirePermission("audit:integrity:verify")
    @GetMapping("/integrity/verify")
    public R<AuditService.IntegrityVerifyResult> verifyIntegrity() {
        return R.ok(auditService.verifyIntegrity());
    }

    @Operation(summary = "分页查询实时异常告警")
    @RequirePermission("menu:audit:overview")
    @GetMapping("/alerts")
    public R<PageResult<AuditAlertEntity>> listAlerts(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String alertType,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return R.ok(auditService.queryAlerts(status, alertType, pageNum, pageSize));
    }

    @Operation(summary = "处置异常告警（确认/解决/忽略）")
    @RequirePermission("audit:alert:handle")
    @PostMapping("/alerts/{id}/handle")
    public R<AuditAlertEntity> handleAlert(
            @PathVariable UUID id,
            @RequestBody HandleAlertRequest request
    ) {
        UserContext user = UserContextHolder.get();
        String operator = user != null && user.username() != null ? user.username() : "admin";
        return R.ok(auditService.handleAlert(id, request.status(), request.comment(), operator));
    }

    @Operation(summary = "查询冷热分离归档历史记录")
    @RequirePermission("menu:audit:overview")
    @GetMapping("/archives")
    public R<List<AuditArchiveLogEntity>> listArchives() {
        return R.ok(auditService.listArchiveLogs());
    }

    @Operation(summary = "手动触发冷热分离归档")
    @RequirePermission("audit:archive:run")
    @PostMapping("/archives/run")
    public R<List<AuditArchiveLogEntity>> runArchive(@RequestBody(required = false) RunArchiveRequest request) {
        UserContext user = UserContextHolder.get();
        String operator = user != null && user.username() != null ? user.username() : "admin";
        Integer days = request != null ? request.retentionDays() : null;
        return R.ok(auditService.runArchive(days, operator));
    }

    @Operation(summary = "带水印合规导出数据变更日志（CSV/JSON）")
    @RequirePermission("audit:export")
    @GetMapping("/data-changes/export")
    public ResponseEntity<byte[]> exportDataChanges(
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(required = false) String bizModule,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actorName,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime endTime
    ) {
        UserContext user = UserContextHolder.get();
        String exporter = user != null && user.username() != null ? user.username() : "admin";
        AuditService.ExportPayload payload = auditService.exportDataChanges(
                format, bizModule, action, actorName, traceId, startTime, endTime, exporter);
        return toFileResponse(payload);
    }

    @Operation(summary = "带水印合规导出 Agent 审计轨迹（CSV/JSON）")
    @RequirePermission("audit:export")
    @GetMapping("/agent-traces/export")
    public ResponseEntity<byte[]> exportAgentTraces(
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) String stepType,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) Boolean blocked,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime endTime
    ) {
        UserContext user = UserContextHolder.get();
        String exporter = user != null && user.username() != null ? user.username() : "admin";
        AuditService.ExportPayload payload = auditService.exportAgentTraces(
                format, sessionId, traceId, stepType, riskLevel, blocked, startTime, endTime, exporter);
        return toFileResponse(payload);
    }

    private ResponseEntity<byte[]> toFileResponse(AuditService.ExportPayload payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(payload.contentType()));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(payload.filename(), StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(payload.content());
    }
}
