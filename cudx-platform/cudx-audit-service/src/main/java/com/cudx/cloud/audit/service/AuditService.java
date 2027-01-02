package com.cudx.cloud.audit.service;

import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.dto.DataChangeAuditRequest;
import com.cudx.cloud.api.audit.dto.LoginAuditEventRequest;
import com.cudx.cloud.audit.dto.AgentTraceQuery;
import com.cudx.cloud.audit.dto.DataChangeQuery;
import com.cudx.cloud.audit.dto.LoginLogQuery;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditDiffUtil;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 审计中心核心业务接口，提供数据变更与 Agent 全链路审计写入、查询、防篡改校验、告警处置、归档与合规导出能力。
 */
public interface AuditService {

    /**
     * 数据变更审计视图对象。
     */
    record DataChangeView(
            UUID id,
            Long seqNo,
            String tenantId,
            String bizModule,
            String bizTable,
            String bizId,
            String action,
            String actorType,
            String actorId,
            String actorName,
            String actorRole,
            String traceId,
            String sessionId,
            String clientIp,
            String requestUri,
            Map<String, Object> beforeData,
            Map<String, Object> afterData,
            List<AuditDiffUtil.FieldDiff> changedFields,
            String executedSql,
            Integer affectedRows,
            String reason,
            String ticketNo,
            String prevHash,
            String recordHash,
            Boolean archived,
            OffsetDateTime createdAt
    ) {}

    /**
     * Agent 全链路审计轨迹视图对象。
     */
    record AgentTraceView(
            UUID id,
            Long seqNo,
            String tenantId,
            String sessionId,
            String turnId,
            String stepId,
            String stepType,
            String traceId,
            String actorId,
            String actorName,
            String agentName,
            String sourceAgent,
            String targetAgent,
            String handoffSummary,
            String handoffStatus,
            String toolName,
            Map<String, Object> toolArgs,
            String toolResult,
            String riskLevel,
            String modelName,
            String promptVersion,
            Map<String, Object> modelParams,
            Integer inputTokens,
            Integer outputTokens,
            Integer totalTokens,
            BigDecimal estimatedCost,
            Long latencyMs,
            String status,
            String errorMessage,
            String approvalStatus,
            String approverId,
            String approverName,
            String approvalComment,
            String guardrailType,
            Boolean blocked,
            String guardrailDetail,
            String inputSummary,
            String outputSummary,
            String prevHash,
            String recordHash,
            Boolean archived,
            OffsetDateTime createdAt
    ) {}

    /**
     * 登录审计日志视图对象。
     */
    record LoginLogView(
            UUID id,
            String tenantId,
            UUID orgId,
            String userId,
            String username,
            String eventType,
            String loginMethod,
            String clientId,
            String status,
            String failureReason,
            String clientIp,
            String userAgent,
            String browser,
            String os,
            String traceId,
            Boolean archived,
            OffsetDateTime createdAt
    ) {}

    /**
     * 单条审计哈希链完整性校验报告。
     */
    record IntegrityChainReport(
            String chainName,
            long totalChecked,
            boolean intact,
            UUID brokenRecordId,
            Long brokenSeqNo,
            String message
    ) {}

    /**
     * 审计防篡改双链完整性校验汇总结果。
     */
    record IntegrityVerifyResult(
            boolean allIntact,
            OffsetDateTime verifiedAt,
            IntegrityChainReport dataChangeChain,
            IntegrityChainReport agentTraceChain
    ) {}

    /**
     * 审计中心看板统计概览指标。
     */
    record DashboardStats(
            long totalDataChanges,
            long todayDataChanges,
            long totalAgentSteps,
            long totalTokens,
            BigDecimal totalEstimatedCost,
            long highRiskOrBlockedCount,
            long openAlertCount,
            long totalLoginLogs,
            long todayLoginLogs,
            long todayFailedLogins,
            int hotRetentionDays,
            Map<String, Long> stepTypeDistribution,
            Map<String, Long> riskDistribution
    ) {}

    /**
     * 合规导出文件载荷。
     */
    record ExportPayload(
            String filename,
            String contentType,
            byte[] content
    ) {
        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ExportPayload other)) {
                return false;
            }
            return Objects.equals(filename, other.filename)
                    && Objects.equals(contentType, other.contentType)
                    && Arrays.equals(content, other.content);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(filename, contentType);
            result = 31 * result + Arrays.hashCode(content);
            return result;
        }

        @Override
        public String toString() {
            return "ExportPayload[filename=" + filename
                    + ", contentType=" + contentType
                    + ", contentLength=" + (content != null ? content.length : 0) + "]";
        }
    }

    /**
     * 追加写入数据变更审计记录并计算哈希链。
     *
     * @param request 数据变更审计上报请求
     * @return 新建审计记录 ID
     */
    UUID recordDataChange(DataChangeAuditRequest request);

    /**
     * 追加写入 Agent 审计事件、计算哈希链并触发实时告警检测。
     *
     * @param request Agent 审计事件上报请求
     * @return 新建审计记录 ID
     */
    UUID recordAgentEvent(AgentAuditEventRequest request);

    /**
     * 分页查询数据变更审计记录。
     *
     * @param query 查询条件
     * @return 数据变更审计分页结果
     */
    PageResult<DataChangeView> queryDataChanges(DataChangeQuery query);

    /**
     * 分页查询 Agent 审计轨迹记录。
     *
     * @param query 查询条件
     * @return Agent 审计轨迹分页结果
     */
    PageResult<AgentTraceView> queryAgentTraces(AgentTraceQuery query);

    /**
     * 按会话 ID 查询 Agent 全链路时间轴。
     *
     * @param sessionId 会话 ID
     * @return 按序列号升序排列的轨迹视图列表
     */
    List<AgentTraceView> getSessionTimeline(String sessionId);

    /**
     * 获取审计中心统计看板指标。
     *
     * @return 看板统计数据
     */
    DashboardStats getDashboardStats();

    /**
     * 校验数据变更链与 Agent 轨迹链的哈希完整性。
     *
     * @return 完整性校验结果
     */
    IntegrityVerifyResult verifyIntegrity();

    /**
     * 获取最近一次防篡改哈希链完整性校验结果（尚未执行过校验时返回 {@code null}）。
     *
     * @return 最近一次完整性校验结果，无记录时返回 {@code null}
     */
    IntegrityVerifyResult getLatestIntegrityResult();

    /**
     * 分页查询实时异常告警记录。
     *
     * @param status    告警状态（可选）
     * @param alertType 告警类型（可选）
     * @param pageNum   页码，从 1 开始
     * @param pageSize  每页条数
     * @return 告警分页结果
     */
    PageResult<AuditAlertEntity> queryAlerts(String status, String alertType, int pageNum, int pageSize);

    /**
     * 处置指定异常告警并记录处理人与处理备注。
     *
     * @param alertId   告警 ID
     * @param status    目标状态（ACKNOWLEDGED / RESOLVED / IGNORED）
     * @param comment   处理备注
     * @param handledBy 处理人用户名
     * @return 更新后的告警实体
     */
    AuditAlertEntity handleAlert(UUID alertId, String status, String comment, String handledBy);

    /**
     * 查询所有冷热分离归档历史日志。
     *
     * @return 按创建时间倒序排列的归档日志列表
     */
    List<AuditArchiveLogEntity> listArchiveLogs();

    /**
     * 执行冷热分离归档，将超过保留天数的未归档审计数据导出至归档文件并标记已归档。
     *
     * @param retentionDays 热数据保留天数（为空或非正数时使用默认配置）
     * @param triggeredBy   触发人或调度任务标识
     * @return 本次生成的归档日志列表
     */
    List<AuditArchiveLogEntity> runArchive(Integer retentionDays, String triggeredBy);

    /**
     * 受控下载指定批次的冷归档 JSONL 文件（强制校验租户归属与安全路径边界）。
     *
     * @param archiveId 归档批次记录 ID
     * @return 归档文件载荷
     */
    ExportPayload downloadArchive(UUID archiveId);

    /**
     * 带水印合规导出数据变更审计日志。
     *
     * @param query    查询与导出格式参数
     * @param exporter 导出操作人
     * @return 导出文件载荷
     */
    ExportPayload exportDataChanges(DataChangeQuery query, String exporter);

    /**
     * 带水印合规导出 Agent 审计轨迹日志。
     *
     * @param query    查询与导出格式参数
     * @param exporter 导出操作人
     * @return 导出文件载荷
     */
    ExportPayload exportAgentTraces(AgentTraceQuery query, String exporter);

    /**
     * 追加写入用户登录/登出/切换组织审计日志，并在失败时触发防暴力破解实时告警评估。
     *
     * @param request 登录审计事件上报请求
     * @return 新建登录审计记录 ID
     */
    UUID recordLoginEvent(LoginAuditEventRequest request);

    /**
     * 分页查询登录审计日志（强制按租户与数据权限隔离）。
     *
     * @param query 登录日志查询条件
     * @return 登录日志分页结果
     */
    PageResult<LoginLogView> queryLoginLogs(LoginLogQuery query);

    /**
     * 带水印合规导出登录审计日志（支持 CSV / JSON）。
     *
     * @param query    查询与导出格式参数
     * @param exporter 导出操作人
     * @return 导出文件载荷
     */
    ExportPayload exportLoginLogs(LoginLogQuery query, String exporter);
}
