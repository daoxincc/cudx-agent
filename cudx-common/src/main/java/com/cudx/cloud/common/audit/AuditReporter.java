package com.cudx.cloud.common.audit;

import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 统一审计异步上报器：
 * 在调用线程同步捕获用户上下文、请求上下文、SkyWalking TraceId 并完成脱敏与 Diff 计算，
 * 随后通过虚拟线程异步推送至 {@code cudx-audit-service}，绝不阻塞主业务流程。
 */
@Slf4j
public class AuditReporter {

    private final RestClient restClient;
    private final boolean enabled;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public AuditReporter(RestClient restClient, boolean enabled) {
        this.restClient = restClient;
        this.enabled = enabled;
    }

    /**
     * 上报数据变更审计（自动采集当前用户、TraceId、IP、URI，自动脱敏并计算字段级 Diff）。
     */
    public void recordDataChange(
            String bizModule,
            String bizTable,
            String bizId,
            String action,
            Map<String, Object> beforeData,
            Map<String, Object> afterData,
            String reason,
            String ticketNo
    ) {
        if (!enabled) {
            return;
        }
        UserContext user = UserContextHolder.get();
        AuditRequestContext reqCtx = AuditRequestContextHolder.get();

        String tenantId = user != null && user.tenantId() != null ? user.tenantId() : "default";
        String actorType = (user != null && user.isAuthenticated())
                ? AuditActorType.USER.name()
                : AuditActorType.SYSTEM.name();
        String actorId = user != null ? user.userId() : "system";
        String actorName = user != null && user.username() != null ? user.username() : "system";
        String actorRole = (user != null && user.roles() != null && !user.roles().isEmpty())
                ? String.join(",", user.roles())
                : "SYSTEM";

        String traceId = resolveTraceId(reqCtx);
        String sessionId = reqCtx != null ? reqCtx.sessionId() : null;
        String clientIp = reqCtx != null ? reqCtx.clientIp() : null;
        String requestUri = reqCtx != null ? reqCtx.requestUri() : null;

        Map<String, Object> sanitizedBefore = AuditSanitizer.sanitizeMap(beforeData);
        Map<String, Object> sanitizedAfter = AuditSanitizer.sanitizeMap(afterData);
        List<AuditDiffUtil.FieldDiff> diffs = AuditDiffUtil.diff(sanitizedBefore, sanitizedAfter);

        DataChangeAuditRequest payload = new DataChangeAuditRequest(
                tenantId,
                bizModule,
                bizTable,
                bizId,
                action,
                actorType,
                actorId,
                actorName,
                actorRole,
                traceId,
                sessionId,
                clientIp,
                requestUri,
                sanitizedBefore,
                sanitizedAfter,
                diffs,
                reason,
                ticketNo
        );
        sendAsync("/api/v1/audit/internal/data-changes", payload, "data-change");
    }

    /**
     * 上报 Agent 专属审计事件（自动脱敏 toolArgs/modelParams 并补齐 TraceId 与用户上下文）。
     */
    public void recordAgentEvent(AgentAuditEventRequest raw) {
        if (!enabled || raw == null) {
            return;
        }
        UserContext user = UserContextHolder.get();
        AuditRequestContext reqCtx = AuditRequestContextHolder.get();

        String tenantId = hasText(raw.tenantId())
                ? raw.tenantId()
                : (user != null && hasText(user.tenantId()) ? user.tenantId() : "default");
        String traceId = hasText(raw.traceId()) ? raw.traceId() : resolveTraceId(reqCtx);
        String actorId = hasText(raw.actorId()) ? raw.actorId() : (user != null ? user.userId() : null);
        String actorName = hasText(raw.actorName()) ? raw.actorName() : (user != null ? user.username() : "anonymous");

        AgentAuditEventRequest sanitized = new AgentAuditEventRequest(
                tenantId,
                raw.sessionId(),
                raw.turnId(),
                raw.stepId(),
                raw.stepType(),
                traceId,
                actorId,
                actorName,
                raw.agentName(),
                raw.sourceAgent(),
                raw.targetAgent(),
                AuditSanitizer.truncate(raw.handoffSummary(), 2000),
                raw.handoffStatus(),
                raw.toolName(),
                AuditSanitizer.sanitizeMap(raw.toolArgs()),
                AuditSanitizer.truncate(raw.toolResult(), 4000),
                hasText(raw.riskLevel()) ? raw.riskLevel() : AuditRiskLevel.LOW.name(),
                raw.modelName(),
                raw.promptVersion(),
                AuditSanitizer.sanitizeMap(raw.modelParams()),
                raw.inputTokens(),
                raw.outputTokens(),
                raw.totalTokens(),
                raw.estimatedCost(),
                raw.latencyMs(),
                hasText(raw.status()) ? raw.status() : "SUCCESS",
                AuditSanitizer.truncate(raw.errorMessage(), 1000),
                raw.approvalStatus(),
                raw.approverId(),
                raw.approverName(),
                AuditSanitizer.truncate(raw.approvalComment(), 1000),
                raw.guardrailType(),
                Boolean.TRUE.equals(raw.blocked()),
                AuditSanitizer.truncate(raw.guardrailDetail(), 2000),
                AuditSanitizer.truncate(raw.inputSummary(), 2000),
                AuditSanitizer.truncate(raw.outputSummary(), 4000)
        );
        sendAsync("/api/v1/audit/internal/agent-events", sanitized, "agent-event");
    }

    public static String resolveCurrentTraceId() {
        return resolveTraceId(AuditRequestContextHolder.get());
    }

    private static String resolveTraceId(AuditRequestContext reqCtx) {
        try {
            String swTid = TraceContext.traceId();
            if (isValidTraceId(swTid)) {
                return swTid;
            }
        } catch (Throwable ignored) {
            // SkyWalking agent not attached
        }
        if (reqCtx != null && isValidTraceId(reqCtx.traceId())) {
            return reqCtx.traceId();
        }
        return "N/A";
    }

    private static boolean isValidTraceId(String tid) {
        return tid != null
                && !tid.isBlank()
                && !"N/A".equalsIgnoreCase(tid)
                && !"Ignored_Trace".equalsIgnoreCase(tid);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private void sendAsync(String uri, Object body, String kind) {
        executor.submit(() -> {
            try {
                restClient.post()
                        .uri(uri)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity();
            } catch (Exception ex) {
                log.warn("Failed to report {} audit event to cudx-audit-service: {}", kind, ex.getMessage());
            }
        });
    }
}
