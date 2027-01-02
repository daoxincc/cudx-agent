package com.cudx.cloud.audit.controller;

import com.cudx.cloud.audit.dto.AgentTraceQuery;
import com.cudx.cloud.audit.dto.DataChangeQuery;
import com.cudx.cloud.audit.dto.LoginLogQuery;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.cudx.cloud.export.model.ExportFile;
import com.cudx.cloud.export.web.ExportResponseHelper;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 审计中心只读查询、防篡改校验、实时告警处置与合规导出接口（不提供任何审计日志修改或删除能力）。
 */
@Tag(name = "审计中心")
@RestController
@RequestMapping("/audit")
public class AuditController {

    private final AuditService auditService;

    /**
     * 构造审计中心控制器。
     *
     * @param auditService 审计业务服务
     */
    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    /**
     * 异常告警处置请求体。
     *
     * @param status  目标处理状态（ACKNOWLEDGED / RESOLVED / IGNORED）
     * @param comment 处理备注说明
     */
    public record HandleAlertRequest(String status, String comment) {}

    /**
     * 手动触发冷热归档请求体。
     *
     * @param retentionDays 热数据保留天数（可选，为空时使用默认配置）
     */
    public record RunArchiveRequest(Integer retentionDays) {}

    /**
     * 查询审计统计看板概览指标。
     *
     * @return 审计看板统计数据
     */
    @Operation(summary = "审计统计看板概览")
    @RequirePermission({"menu:audit:overview", "menu:audit:agent-traces"})
    @GetMapping("/dashboard")
    public R<AuditService.DashboardStats> dashboard() {
        return R.ok(auditService.getDashboardStats());
    }

    /**
     * 分页查询数据变更审计日志。
     *
     * @param query 数据变更查询条件
     * @return 数据变更审计分页结果
     */
    @Operation(summary = "分页查询数据变更审计日志")
    @RequirePermission("menu:audit:data-changes")
    @GetMapping("/data-changes")
    public R<PageResult<AuditService.DataChangeView>> listDataChanges(@ModelAttribute DataChangeQuery query) {
        return R.ok(auditService.queryDataChanges(query));
    }

    /**
     * 分页查询 Agent 专属审计轨迹。
     *
     * @param query Agent 审计轨迹查询条件
     * @return Agent 审计轨迹分页结果
     */
    @Operation(summary = "分页查询 Agent 专属审计轨迹")
    @RequirePermission("menu:audit:agent-traces")
    @GetMapping("/agent-traces")
    public R<PageResult<AuditService.AgentTraceView>> listAgentTraces(@ModelAttribute AgentTraceQuery query) {
        return R.ok(auditService.queryAgentTraces(query));
    }

    /**
     * 按会话 ID 查询 Agent 全链路时间轴。
     *
     * @param sessionId 会话 ID
     * @return 按序列号升序排列的 Agent 轨迹列表
     */
    @Operation(summary = "按会话查询 Agent 全链路时间轴")
    @RequirePermission("menu:audit:agent-traces")
    @GetMapping("/agent-traces/session/{sessionId}")
    public R<List<AuditService.AgentTraceView>> sessionTimeline(@PathVariable String sessionId) {
        return R.ok(auditService.getSessionTimeline(sessionId));
    }

    /**
     * 执行防篡改哈希链完整性校验。
     *
     * @return 数据变更与 Agent 轨迹双链完整性校验结果
     */
    @Operation(summary = "防篡改哈希链完整性校验")
    @RequirePermission("audit:integrity:verify")
    @GetMapping("/integrity/verify")
    public R<AuditService.IntegrityVerifyResult> verifyIntegrity() {
        return R.ok(auditService.verifyIntegrity());
    }

    /**
     * 查询最近一次防篡改哈希链完整性校验结果快照。
     *
     * @return 最近一次完整性校验结果，尚未校验过时 data 为 null
     */
    @Operation(summary = "查询最近一次防篡改哈希链校验结果")
    @RequirePermission("menu:audit:overview")
    @GetMapping("/integrity/latest")
    public R<AuditService.IntegrityVerifyResult> latestIntegrity() {
        return R.ok(auditService.getLatestIntegrityResult());
    }

    /**
     * 分页查询实时异常告警列表。
     *
     * @param status    告警状态（可选）
     * @param alertType 告警类型（可选）
     * @param pageNum   页码，从 1 开始
     * @param pageSize  每页条数
     * @return 告警分页结果
     */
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

    /**
     * 处置指定异常告警（确认、解决或忽略）。
     *
     * @param id      告警记录 ID
     * @param request 处置状态与备注请求体
     * @return 更新后的告警实体
     */
    @Operation(summary = "处置异常告警（确认/解决/忽略）")
    @RequirePermission("audit:alert:handle")
    @PostMapping("/alerts/{id}/handle")
    public R<AuditAlertEntity> handleAlert(
            @PathVariable UUID id,
            @RequestBody HandleAlertRequest request
    ) {
        UserContext user = UserContextHolder.get();
        String operator = user != null && user.username() != null ? user.username() : BuiltInRoleConstants.USERNAME_ADMIN;
        return R.ok(auditService.handleAlert(id, request.status(), request.comment(), operator));
    }

    /**
     * 查询冷热分离归档历史记录列表。
     *
     * @return 按创建时间倒序排列的归档日志列表
     */
    @Operation(summary = "查询冷热分离归档历史记录")
    @RequirePermission("menu:audit:overview")
    @GetMapping("/archives")
    public R<List<AuditArchiveLogEntity>> listArchives() {
        return R.ok(auditService.listArchiveLogs());
    }

    /**
     * 手动触发冷热分离归档任务。
     *
     * @param request 归档参数请求体（可选）
     * @return 本次归档生成的记录列表
     */
    @Operation(summary = "手动触发冷热分离归档")
    @RequirePermission("audit:archive:run")
    @PostMapping("/archives/run")
    public R<List<AuditArchiveLogEntity>> runArchive(@RequestBody(required = false) RunArchiveRequest request) {
        UserContext user = UserContextHolder.get();
        String operator = user != null && user.username() != null ? user.username() : BuiltInRoleConstants.USERNAME_ADMIN;
        Integer days = request != null ? request.retentionDays() : null;
        return R.ok(auditService.runArchive(days, operator));
    }

    /**
     * 受控下载指定冷归档批次的 JSONL 归档文件。
     *
     * @param id 归档批次 ID
     * @return 附件文件下载响应
     */
    @Operation(summary = "受控下载冷归档文件")
    @RequirePermission("audit:export")
    @GetMapping("/archives/{id}/download")
    public ResponseEntity<byte[]> downloadArchive(@PathVariable UUID id) {
        AuditService.ExportPayload payload = auditService.downloadArchive(id);
        return toFileResponse(payload);
    }

    /**
     * 带水印合规导出数据变更审计日志（支持 XLSX / JSON）。
     *
     * @param query 数据变更查询与导出参数
     * @return 附件文件下载响应
     */
    @Operation(summary = "带水印合规导出数据变更日志（XLSX/JSON）")
    @RequirePermission("audit:export")
    @GetMapping("/data-changes/export")
    public ResponseEntity<byte[]> exportDataChanges(@ModelAttribute DataChangeQuery query) {
        UserContext user = UserContextHolder.get();
        String exporter = user != null && user.username() != null ? user.username() : BuiltInRoleConstants.USERNAME_ADMIN;
        AuditService.ExportPayload payload = auditService.exportDataChanges(query, exporter);
        return toFileResponse(payload);
    }

    /**
     * 带水印合规导出 Agent 审计轨迹（支持 XLSX / JSON）。
     *
     * @param query Agent 审计轨迹查询与导出参数
     * @return 附件文件下载响应
     */
    @Operation(summary = "带水印合规导出 Agent 审计轨迹（XLSX/JSON）")
    @RequirePermission("audit:export")
    @GetMapping("/agent-traces/export")
    public ResponseEntity<byte[]> exportAgentTraces(@ModelAttribute AgentTraceQuery query) {
        UserContext user = UserContextHolder.get();
        String exporter = user != null && user.username() != null ? user.username() : BuiltInRoleConstants.USERNAME_ADMIN;
        AuditService.ExportPayload payload = auditService.exportAgentTraces(query, exporter);
        return toFileResponse(payload);
    }

    /**
     * 分页查询用户登录/登出/切换组织审计日志。
     *
     * @param query 登录日志查询条件
     * @return 登录审计日志分页结果
     */
    @Operation(summary = "分页查询登录审计日志")
    @RequirePermission("menu:audit:login-logs")
    @GetMapping("/login-logs")
    public R<PageResult<AuditService.LoginLogView>> listLoginLogs(@ModelAttribute LoginLogQuery query) {
        return R.ok(auditService.queryLoginLogs(query));
    }

    /**
     * 带水印合规导出登录审计日志（支持 XLSX / JSON）。
     *
     * @param query 登录日志查询与导出参数
     * @return 附件文件下载响应
     */
    @Operation(summary = "带水印合规导出登录审计日志（XLSX/JSON）")
    @RequirePermission("audit:login:export")
    @GetMapping("/login-logs/export")
    public ResponseEntity<byte[]> exportLoginLogs(@ModelAttribute LoginLogQuery query) {
        UserContext user = UserContextHolder.get();
        String exporter = user != null && user.username() != null ? user.username() : BuiltInRoleConstants.USERNAME_ADMIN;
        AuditService.ExportPayload payload = auditService.exportLoginLogs(query, exporter);
        return toFileResponse(payload);
    }

    /**
     * 将导出载荷封装为带下载响应头的 HTTP 文件响应。
     *
     * @param payload 导出文件载荷
     * @return 文件下载响应实体
     */
    private ResponseEntity<byte[]> toFileResponse(AuditService.ExportPayload payload) {
        return ExportResponseHelper.toResponseEntity(
                new ExportFile(payload.filename(), payload.contentType(), payload.content())
        );
    }
}
