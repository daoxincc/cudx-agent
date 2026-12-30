package com.cudx.cloud.api.audit;

import com.cudx.cloud.api.audit.client.AuditInternalClient;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.dto.DataChangeAuditRequest;
import com.cudx.cloud.api.audit.dto.LoginAuditEventRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.api.audit.enums.LoginAuditEventType;
import com.cudx.cloud.api.audit.enums.LoginAuditMethod;
import com.cudx.cloud.common.audit.AuditActionType;
import com.cudx.cloud.common.audit.AuditActorType;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.audit.AuditRiskAssessment;
import com.cudx.cloud.common.audit.AuditRiskAssessor;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditRiskSource;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 统一审计异步上报器：
 * 在调用线程同步捕获用户上下文、请求上下文、SkyWalking TraceId 并完成敏感字段脱敏，
 * 随后通过虚拟线程异步推送至 {@code cudx-audit-service}，绝不阻塞主业务流程。
 */
@Slf4j
public class AuditReporter implements AutoCloseable {

    private final AuditInternalClient auditClient;
    private final boolean enabled;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("cudx-audit-reporter-", 0).factory()
    );

    /**
     * 构造审计异步上报器。
     *
     * @param auditClient 声明式审计内部上报客户端（{@code @HttpExchange}）
     * @param enabled     是否启用远端审计上报
     */
    public AuditReporter(AuditInternalClient auditClient, boolean enabled) {
        this.auditClient = auditClient;
        this.enabled = enabled;
    }

    /**
     * 数据变更审计上报命令对象。
     *
     * @param bizModule  业务模块标识
     * @param bizTable   业务表名
     * @param bizId      业务主键 ID
     * @param action     操作类型
     * @param beforeData   变更前数据
     * @param afterData    变更后数据
     * @param executedSql  脱敏后的执行 SQL
     * @param affectedRows 影响行数
     * @param reason       变更原因
     * @param ticketNo     关联工单号
     */
    public record DataChangeCommand(
            String bizModule,
            String bizTable,
            String bizId,
            String action,
            Map<String, Object> beforeData,
            Map<String, Object> afterData,
            String executedSql,
            Integer affectedRows,
            String reason,
            String ticketNo
    ) {
        /**
         * 兼容无 SQL 场景的便捷构造方法。
         */
        public DataChangeCommand(
                String bizModule,
                String bizTable,
                String bizId,
                String action,
                Map<String, Object> beforeData,
                Map<String, Object> afterData,
                String reason,
                String ticketNo
        ) {
            this(bizModule, bizTable, bizId, action, beforeData, afterData, null, null, reason, ticketNo);
        }
    }

    /**
     * 上报数据变更审计（自动采集当前用户、TraceId、IP、URI 并执行敏感字段脱敏）。
     *
     * @param cmd 数据变更审计命令
     */
    public void recordDataChange(DataChangeCommand cmd) {
        if (!enabled || cmd == null) {
            return;
        }
        UserContext user = UserContextHolder.get();
        AuditRequestContext reqCtx = AuditRequestContextHolder.get();

        String tenantId = user != null && user.tenantId() != null ? user.tenantId() : TenantConstants.DEFAULT_TENANT;
        AuditActorType actorType = (user != null && user.isAuthenticated())
                ? AuditActorType.USER
                : AuditActorType.SYSTEM;
        String actorId = user != null ? user.userId() : "system";
        String actorName = user != null && user.username() != null ? user.username() : "system";
        String actorRole = (user != null && user.roles() != null && !user.roles().isEmpty())
                ? String.join(",", user.roles())
                : AuditActorType.SYSTEM.name();

        String traceId = resolveTraceId(reqCtx);
        String sessionId = reqCtx != null ? reqCtx.sessionId() : null;
        String clientIp = reqCtx != null ? reqCtx.clientIp() : null;
        String requestUri = reqCtx != null ? reqCtx.requestUri() : null;

        Map<String, Object> sanitizedBefore = AuditSanitizer.sanitizeMap(cmd.beforeData());
        Map<String, Object> sanitizedAfter = AuditSanitizer.sanitizeMap(cmd.afterData());

        DataChangeAuditRequest payload = new DataChangeAuditRequest(
                tenantId,
                cmd.bizModule(),
                cmd.bizTable(),
                cmd.bizId(),
                AuditActionType.fromString(cmd.action()),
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
                AuditSanitizer.truncate(cmd.executedSql(), 8000),
                cmd.affectedRows(),
                cmd.reason(),
                cmd.ticketNo()
        );
        sendAsync("data-change", () -> auditClient.recordDataChange(payload));
    }

    /**
     * 上报 Agent 专属审计事件（自动脱敏 toolArgs/modelParams 并补齐 TraceId 与用户上下文）。
     *
     * @param raw 原始 Agent 审计事件请求
     */
    public void recordAgentEvent(AgentAuditEventRequest raw) {
        if (!enabled || raw == null) {
            return;
        }
        UserContext user = UserContextHolder.get();
        AuditRequestContext reqCtx = AuditRequestContextHolder.get();

        String tenantId = hasText(raw.tenantId())
                ? raw.tenantId()
                : (user != null && hasText(user.tenantId()) ? user.tenantId() : TenantConstants.DEFAULT_TENANT);
        String traceId = hasText(raw.traceId()) ? raw.traceId() : resolveTraceId(reqCtx);
        String actorId = hasText(raw.actorId()) ? raw.actorId() : (user != null ? user.userId() : null);
        String actorName = hasText(raw.actorName()) ? raw.actorName() : (user != null ? user.username() : "anonymous");

        // 若调用方未显式指定风险等级，按步骤类型自动走 Prompt / ToolCall 双评估入口兜底补齐
        AuditRiskAssessment autoRisk = resolveAutoRisk(raw);
        AuditRiskLevel riskLevel = raw.riskLevel() != null
                ? raw.riskLevel()
                : autoRisk.level();
        String guardrailType = hasText(raw.guardrailType()) ? raw.guardrailType() : autoRisk.guardrailType();
        String guardrailDetail = hasText(raw.guardrailDetail()) ? raw.guardrailDetail() : autoRisk.detail();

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
                riskLevel,
                raw.modelName(),
                raw.promptVersion(),
                AuditSanitizer.sanitizeMap(raw.modelParams()),
                raw.inputTokens(),
                raw.outputTokens(),
                raw.totalTokens(),
                raw.estimatedCost(),
                raw.latencyMs(),
                raw.status() != null ? raw.status() : AuditStatus.SUCCESS,
                AuditSanitizer.truncate(raw.errorMessage(), 1000),
                raw.approvalStatus(),
                raw.approverId(),
                raw.approverName(),
                AuditSanitizer.truncate(raw.approvalComment(), 1000),
                guardrailType,
                Boolean.TRUE.equals(raw.blocked()),
                AuditSanitizer.truncate(guardrailDetail, 2000),
                AuditSanitizer.truncate(raw.inputSummary(), 2000),
                AuditSanitizer.truncate(raw.outputSummary(), 4000)
        );
        sendAsync("agent-event", () -> auditClient.recordAgentEvent(sanitized));
    }

    /**
     * 异步上报用户登录、登出或切换组织审计事件（自动补齐租户、客户端 IP 与 TraceId）。
     *
     * @param raw 原始登录审计事件请求
     */
    public void recordLoginEvent(LoginAuditEventRequest raw) {
        if (!enabled || raw == null) {
            return;
        }
        UserContext user = UserContextHolder.get();
        AuditRequestContext reqCtx = AuditRequestContextHolder.get();

        String tenantId = hasText(raw.tenantId())
                ? raw.tenantId().trim()
                : (user != null && hasText(user.tenantId()) ? user.tenantId() : TenantConstants.DEFAULT_TENANT);
        String clientIp = hasText(raw.clientIp())
                ? raw.clientIp().trim()
                : (reqCtx != null ? reqCtx.clientIp() : null);
        String traceId = hasText(raw.traceId()) ? raw.traceId().trim() : resolveTraceId(reqCtx);
        String username = hasText(raw.username())
                ? raw.username().trim()
                : (user != null && hasText(user.username()) ? user.username() : "unknown");

        LoginAuditEventRequest payload = new LoginAuditEventRequest(
                tenantId,
                raw.orgId(),
                hasText(raw.userId()) ? raw.userId().trim() : (user != null ? user.userId() : null),
                AuditSanitizer.truncate(username, 128),
                raw.eventType() != null ? raw.eventType() : LoginAuditEventType.LOGIN,
                raw.loginMethod() != null ? raw.loginMethod() : LoginAuditMethod.PASSWORD,
                AuditSanitizer.truncate(raw.clientId(), 64),
                raw.status() != null ? raw.status() : AuditStatus.SUCCESS,
                AuditSanitizer.truncate(raw.failureReason(), 512),
                AuditSanitizer.truncate(clientIp, 64),
                AuditSanitizer.truncate(raw.userAgent(), 512),
                AuditSanitizer.truncate(traceId, 128)
        );
        sendAsync("login-event", () -> auditClient.recordLoginEvent(payload));
    }

    /**
     * 根据 Agent 审计事件的步骤类型自动评估风险等级与护栏信息。
     *
     * @param raw 原始 Agent 审计事件请求
     * @return 风险评估结果
     */
    private AuditRiskAssessment resolveAutoRisk(AgentAuditEventRequest raw) {
        if (raw.riskLevel() != null) {
            return AuditRiskAssessment.low(AuditRiskSource.PROMPT);
        }
        AgentAuditEventType stepType = AgentAuditEventType.parseOrNull(raw.stepType());
        if (stepType == AgentAuditEventType.TOOL_CALL || stepType == AgentAuditEventType.MCP_CALL) {
            return AuditRiskAssessor.assessToolCall(raw.toolName(), raw.toolArgs());
        }
        if (stepType == AgentAuditEventType.USER_INPUT || stepType == AgentAuditEventType.LLM_CALL) {
            return AuditRiskAssessor.assessPrompt(raw.inputSummary());
        }
        return AuditRiskAssessment.low(AuditRiskSource.PROMPT);
    }

    /**
     * 解析当前线程上下文中的有效链路 TraceId。
     *
     * @return 有效 TraceId，无法解析时返回 {@code "N/A"}
     */
    public static String resolveCurrentTraceId() {
        return resolveTraceId(AuditRequestContextHolder.get());
    }

    /**
     * 优先从 SkyWalking 上下文获取 TraceId，不可用时回退至请求审计上下文。
     *
     * @param reqCtx 当前请求审计上下文
     * @return 有效 TraceId，无法解析时返回 {@code "N/A"}
     */
    private static String resolveTraceId(AuditRequestContext reqCtx) {
        try {
            String swTid = TraceContext.traceId();
            if (isValidTraceId(swTid)) {
                return swTid;
            }
        } catch (LinkageError | RuntimeException ex) {
            log.debug("SkyWalking TraceContext unavailable in AuditReporter: {}", ex.getMessage());
        }
        if (reqCtx != null && isValidTraceId(reqCtx.traceId())) {
            return reqCtx.traceId();
        }
        return "N/A";
    }

    /**
     * 判断 TraceId 是否为有效值（非空且非占位符）。
     *
     * @param tid 待校验的 TraceId
     * @return 有效返回 {@code true}，否则返回 {@code false}
     */
    private static boolean isValidTraceId(String tid) {
        return tid != null
                && !tid.isBlank()
                && !"N/A".equalsIgnoreCase(tid)
                && !"Ignored_Trace".equalsIgnoreCase(tid);
    }

    /**
     * 判断字符串是否包含非空白字符。
     *
     * @param value 待判断字符串
     * @return 非空白返回 {@code true}，否则返回 {@code false}
     */
    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 通过虚拟线程异步执行声明式审计上报任务，失败时记录告警日志但不抛出异常。
     *
     * @param kind   审计事件类型标识（用于异常日志区分）
     * @param action 上报执行动作
     */
    private void sendAsync(String kind, Runnable action) {
        executor.submit(UserContextHolder.wrap(() -> {
            try {
                action.run();
            } catch (Exception ex) {
                log.warn("Failed to report {} audit event to cudx-audit-service: {}", kind, ex.getMessage());
            }
        }));
    }

    /**
     * 关闭内部异步上报执行器，释放线程资源。
     */
    @Override
    public void close() {
        executor.shutdown();
    }
}
