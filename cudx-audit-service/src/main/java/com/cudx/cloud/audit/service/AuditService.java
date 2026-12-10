package com.cudx.cloud.audit.service;

import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AgentAuditEventRequest;
import com.cudx.cloud.common.audit.AuditDiffUtil;
import com.cudx.cloud.common.audit.DataChangeAuditRequest;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface AuditService {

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
            String reason,
            String ticketNo,
            String prevHash,
            String recordHash,
            Boolean archived,
            OffsetDateTime createdAt
    ) {}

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

    record IntegrityChainReport(
            String chainName,
            long totalChecked,
            boolean intact,
            UUID brokenRecordId,
            Long brokenSeqNo,
            String message
    ) {}

    record IntegrityVerifyResult(
            boolean allIntact,
            OffsetDateTime verifiedAt,
            IntegrityChainReport dataChangeChain,
            IntegrityChainReport agentTraceChain
    ) {}

    record DashboardStats(
            long totalDataChanges,
            long todayDataChanges,
            long totalAgentSteps,
            long totalTokens,
            BigDecimal totalEstimatedCost,
            long highRiskOrBlockedCount,
            long openAlertCount,
            int hotRetentionDays,
            Map<String, Long> stepTypeDistribution,
            Map<String, Long> riskDistribution
    ) {}

    record ExportPayload(
            String filename,
            String contentType,
            byte[] content
    ) {}

    UUID recordDataChange(DataChangeAuditRequest request);

    UUID recordAgentEvent(AgentAuditEventRequest request);

    PageResult<DataChangeView> queryDataChanges(
            String bizModule,
            String bizTable,
            String bizId,
            String action,
            String actorType,
            String actorName,
            String traceId,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            int pageNum,
            int pageSize
    );

    PageResult<AgentTraceView> queryAgentTraces(
            String sessionId,
            String traceId,
            String stepType,
            String riskLevel,
            String modelName,
            String actorName,
            Boolean blocked,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            int pageNum,
            int pageSize
    );

    List<AgentTraceView> getSessionTimeline(String sessionId);

    DashboardStats getDashboardStats();

    IntegrityVerifyResult verifyIntegrity();

    PageResult<AuditAlertEntity> queryAlerts(String status, String alertType, int pageNum, int pageSize);

    AuditAlertEntity handleAlert(UUID alertId, String status, String comment, String handledBy);

    List<AuditArchiveLogEntity> listArchiveLogs();

    List<AuditArchiveLogEntity> runArchive(Integer retentionDays, String triggeredBy);

    ExportPayload exportDataChanges(
            String format,
            String bizModule,
            String action,
            String actorName,
            String traceId,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            String exporter
    );

    ExportPayload exportAgentTraces(
            String format,
            String sessionId,
            String traceId,
            String stepType,
            String riskLevel,
            Boolean blocked,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            String exporter
    );
}
