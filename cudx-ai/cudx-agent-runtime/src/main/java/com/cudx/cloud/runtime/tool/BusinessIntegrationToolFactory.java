package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.enums.AssetType;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.runtime.dto.AiToolCallRecord;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.runtime.enums.ThoughtStepType;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.trace.AgentTraceRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 业务系统外部接口动态工具工厂。
 * <p>
 * 将外部接口集成中心已启用且绑定到当前 Agent/调用请求的 REST/SOAP 接口，
 * 结合 {@code role_asset_grant(TOOL)} 角色白名单过滤后，动态封装为 Spring AI {@link ToolCallback}，
 * 执行时自动完成思考链回调、调用审计落库与敏感信息脱敏。
 */
@Slf4j
@Component
public class BusinessIntegrationToolFactory {

    private static final int MAX_RESULT_CHARS = 6000;
    private static final String TOOL_NAME_PREFIX = "biz_";

    private final IntegrationClient integrationClient;
    private final AgentAppInternalClient agentAppInternalClient;
    private final AuditReporter auditReporter;
    private final ObjectMapper objectMapper;
    private final ToolExecutionGuard toolExecutionGuard;
    private final AgentTraceRecorder traceRecorder;

    /**
     * 兼容构造方法（默认使用本地幂等与审批守护器，供单元测试直接实例化）。
     */
    public BusinessIntegrationToolFactory(IntegrationClient integrationClient,
                                          AgentAppInternalClient agentAppInternalClient,
                                          AuditReporter auditReporter,
                                          ObjectMapper objectMapper) {
        this(integrationClient, agentAppInternalClient, auditReporter, objectMapper,
                ToolExecutionGuard.localDefault(objectMapper), null);
    }

    /**
     * 兼容五参构造方法（供单元测试使用）。
     */
    public BusinessIntegrationToolFactory(IntegrationClient integrationClient,
                                          AgentAppInternalClient agentAppInternalClient,
                                          AuditReporter auditReporter,
                                          ObjectMapper objectMapper,
                                          ToolExecutionGuard toolExecutionGuard) {
        this(integrationClient, agentAppInternalClient, auditReporter, objectMapper, toolExecutionGuard, null);
    }

    /**
     * Spring 自动装配构造方法，注入工具幂等与高危审批守护器及 Trace 采集器。
     */
    @Autowired
    public BusinessIntegrationToolFactory(IntegrationClient integrationClient,
                                          AgentAppInternalClient agentAppInternalClient,
                                          AuditReporter auditReporter,
                                          ObjectMapper objectMapper,
                                          ToolExecutionGuard toolExecutionGuard,
                                          ObjectProvider<AgentTraceRecorder> traceRecorderProvider) {
        this.integrationClient = integrationClient;
        this.agentAppInternalClient = agentAppInternalClient;
        this.auditReporter = auditReporter;
        this.objectMapper = objectMapper;
        this.toolExecutionGuard = toolExecutionGuard != null
                ? toolExecutionGuard
                : ToolExecutionGuard.localDefault(objectMapper);
        this.traceRecorder = traceRecorderProvider != null && traceRecorderProvider.getIfAvailable() != null
                ? traceRecorderProvider.getIfAvailable()
                : AgentTraceRecorder.noop(objectMapper);
    }

    /**
     * 构建动态业务工具的上下文参数对象。
     *
     * @param tenantId         租户标识
     * @param runId            当前运行追踪 ID
     * @param sessionId        会话 ID 或业务单据 ID
     * @param agentCode        Agent 应用或调用模块编码
     * @param actorId          操作人 ID
     * @param actorName        操作人名称
     * @param traceId          链路追踪 ID
     * @param boundToolCodes   允许挂载的业务接口编码列表
     * @param userRoles        当前用户角色集合
     * @param admin            当前用户是否为租户管理员
     * @param onThoughtStep    可选 SSE 思考步骤回调
     * @param onToolCallRecord 可选工具调用记录收集回调
     * @param dryRunSimulation 是否处于评测沙箱模拟模式（保留工具定义与参数校验，严禁触发真实外部业务接口调用）
     */
    public record ToolBuildContext(
            String tenantId,
            String runId,
            String sessionId,
            String agentCode,
            String actorId,
            String actorName,
            String traceId,
            List<String> boundToolCodes,
            Set<String> userRoles,
            boolean admin,
            Consumer<Map<String, Object>> onThoughtStep,
            Consumer<AiToolCallRecord> onToolCallRecord,
            boolean dryRunSimulation
    ) {
        /** 向后兼容 12 参构造器（默认非模拟模式）。 */
        public ToolBuildContext(
                String tenantId,
                String runId,
                String sessionId,
                String agentCode,
                String actorId,
                String actorName,
                String traceId,
                List<String> boundToolCodes,
                Set<String> userRoles,
                boolean admin,
                Consumer<Map<String, Object>> onThoughtStep,
                Consumer<AiToolCallRecord> onToolCallRecord
        ) {
            this(tenantId, runId, sessionId, agentCode, actorId, actorName, traceId,
                    boundToolCodes, userRoles, admin, onThoughtStep, onToolCallRecord, false);
        }
    }

    /**
     * 业务工具构建结果。
     *
     * @param callbacks 可直接注册到 Spring AI {@code ChatClient} 的工具回调列表
     * @param endpoints 最终通过鉴权并成功挂载的接口摘要列表
     */
    public record ToolBuildResult(
            List<ToolCallback> callbacks,
            List<IntegrationEndpointSummary> endpoints
    ) {
        /** 空构建结果常量 */
        public static final ToolBuildResult EMPTY = new ToolBuildResult(List.of(), List.of());
    }

    /**
     * 按绑定清单与角色白名单构建当前运行允许调用的业务接口 {@link ToolCallback} 列表。
     *
     * @param ctx 构建上下文
     * @return 构建结果（含工具回调与接口摘要）
     */
    public ToolBuildResult buildTools(ToolBuildContext ctx) {
        if (ctx == null || ctx.tenantId() == null || ctx.tenantId().isBlank()
                || ctx.boundToolCodes() == null || ctx.boundToolCodes().isEmpty()) {
            return ToolBuildResult.EMPTY;
        }
        Set<String> requestedCodes = new LinkedHashSet<>();
        for (String code : ctx.boundToolCodes()) {
            if (code != null && !code.isBlank()) {
                requestedCodes.add(code.trim());
            }
        }
        if (requestedCodes.isEmpty()) {
            return ToolBuildResult.EMPTY;
        }

        List<IntegrationEndpointSummary> allEnabled = fetchEnabledEndpoints(ctx.tenantId());
        if (allEnabled.isEmpty()) {
            return ToolBuildResult.EMPTY;
        }
        Map<String, List<String>> toolGrantMap = fetchToolGrantMap(ctx.tenantId());

        List<ToolCallback> callbacks = new ArrayList<>();
        List<IntegrationEndpointSummary> authorized = new ArrayList<>();
        for (IntegrationEndpointSummary ep : allEnabled) {
            if (!requestedCodes.contains(ep.endpointCode())) {
                continue;
            }
            if (!isRoleAuthorized(ep, toolGrantMap, ctx.userRoles(), ctx.admin())) {
                log.info("跳过未授权的业务工具「{}」: actor={}", ep.endpointCode(), ctx.actorId());
                continue;
            }
            authorized.add(ep);
            callbacks.add(createToolCallback(ep, ctx));
        }
        return new ToolBuildResult(callbacks, authorized);
    }

    /**
     * 为单个外部业务接口构建 Spring AI ToolCallback（捕获并透传调用方用户上下文）。
     *
     * @param ep  外部业务接口摘要
     * @param ctx 动态业务工具构建上下文
     * @return 构建完成的工具回调实例
     */
    private ToolCallback createToolCallback(IntegrationEndpointSummary ep, ToolBuildContext ctx) {
        String toolName = toSafeToolName(ep.endpointCode());
        String description = buildToolDescription(ep);
        String inputSchema = buildInputSchemaJson(ep.paramNames());
        ToolDefinition definition = DefaultToolDefinition.builder()
                .name(toolName)
                .description(description)
                .inputSchema(inputSchema)
                .build();
        UserContext callerContext = UserContextHolder.get();

        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                if (callerContext == null) {
                    return executeEndpointTool(ep, toolName, toolInput, ctx);
                }
                return UserContextHolder.runWith(callerContext,
                        () -> executeEndpointTool(ep, toolName, toolInput, ctx));
            }
        };
    }

    /**
     * 执行业务接口代理调用并完成思考链通知与审计上报。
     *
     * @param ep        外部业务接口摘要
     * @param toolName  清洗后的工具名称
     * @param toolInput 大模型传入的 JSON 工具入参
     * @param ctx       动态业务工具构建上下文
     * @return 格式化后的工具执行结果文本
     */
    private String executeEndpointTool(IntegrationEndpointSummary ep,
                                       String toolName,
                                       String toolInput,
                                       ToolBuildContext ctx) {
        String stepId = "biz-tool-" + UUID.randomUUID().toString().substring(0, 6);
        OffsetDateTime startedAt = OffsetDateTime.now();
        long startMs = startedAt.toInstant().toEpochMilli();
        emitStep(ctx.onThoughtStep(), Map.of(
                "stepId", stepId,
                "type", ThoughtStepType.TOOL.name(),
                "title", "正在调用业务接口: " + ep.endpointName(),
                "status", TraceStatus.RUNNING.name()
        ));

        AuditRiskLevel riskLevel = resolveToolRiskLevel(ep.httpMethod());

        // P0/P1：发布门禁评测沙箱隔离 —— 先执行严格 JSON 语法与必填字段校验，再返回模拟结果，严禁发起真实外部写入
        if (ctx.dryRunSimulation()) {
            long durationMs = System.currentTimeMillis() - startMs;
            DryRunValidationResult validation = validateDryRunToolInput(ep, toolInput);
            if (!validation.valid()) {
                String errorOutput = serializeSimulatedValidationError(ep, validation.errorMessage());
                emitStep(ctx.onThoughtStep(), Map.of(
                        "stepId", stepId,
                        "type", ThoughtStepType.TOOL.name(),
                        "title", "评测沙箱参数校验失败: " + ep.endpointName(),
                        "status", TraceStatus.ERROR.name()
                ));
                recordToolCall(ctx.onToolCallRecord(), new AiToolCallRecord(
                        ep.endpointCode(), false, durationMs, truncate(errorOutput, 300)));
                reportToolAudit(new ToolAuditCommand(ctx, ep, toolName, validation.parsedParams(), errorOutput,
                        false, durationMs, riskLevel, validation.errorMessage()));
                recordToolSpan(new ToolSpanCommand(ctx, ep, toolName, validation.parsedParams(), errorOutput,
                        TraceStatus.ERROR, startedAt, durationMs, false, "TOOL_VALIDATION_ERROR",
                        validation.errorMessage()));
                return errorOutput;
            }
            String simulatedOutput = serializeSimulatedToolOutput(ep, validation.parsedParams());
            emitStep(ctx.onThoughtStep(), Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.TOOL.name(),
                    "title", "评测沙箱模拟执行（已隔离外部写入）: " + ep.endpointName(),
                    "status", TraceStatus.SUCCESS.name()
            ));
            recordToolCall(ctx.onToolCallRecord(), new AiToolCallRecord(
                    ep.endpointCode(), true, durationMs, truncate(simulatedOutput, 300)));
            reportToolAudit(new ToolAuditCommand(ctx, ep, toolName, validation.parsedParams(), simulatedOutput,
                    true, durationMs, riskLevel, null));
            recordToolSpan(new ToolSpanCommand(ctx, ep, toolName, validation.parsedParams(), simulatedOutput,
                    TraceStatus.SUCCESS, startedAt, durationMs, false, null, null));
            return simulatedOutput;
        }

        Map<String, Object> params = parseToolInput(toolInput);

        // 写工具幂等防重与高危操作 HITL 人工审批前置拦截
        ToolExecutionGuard.GuardCheckResult guard = toolExecutionGuard.beforeExecute(
                new ToolExecutionGuard.ToolGuardContext(
                        ctx.tenantId(), ctx.runId(), ctx.sessionId(), ctx.actorId(),
                        ep.endpointCode(), ep.endpointName(), ep.httpMethod(), params
                ));
        if (guard.hitlMeta() != null) {
            recordHitlSpan(ctx, ep, params, guard.hitlMeta());
        }
        if (!guard.shouldExecute()) {
            long durationMs = System.currentTimeMillis() - startMs;
            String shortCircuit = guard.shortCircuitOutput();
            emitStep(ctx.onThoughtStep(), Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.TOOL.name(),
                    "title", "业务接口受控拦截/幂等复用: " + ep.endpointName(),
                    "status", TraceStatus.SUCCESS.name()
            ));
            recordToolCall(ctx.onToolCallRecord(), new AiToolCallRecord(
                    ep.endpointCode(), true, durationMs, truncate(shortCircuit, 300)));
            reportToolAudit(new ToolAuditCommand(ctx, ep, toolName, params, shortCircuit, true, durationMs, riskLevel, null));
            TraceStatus spanStatus = guard.idempotentHit() ? TraceStatus.SUCCESS : TraceStatus.BLOCKED;
            recordToolSpan(new ToolSpanCommand(ctx, ep, toolName, params, shortCircuit, spanStatus,
                    startedAt, durationMs, guard.idempotentHit(), guard.idempotentHit() ? null : "TOOL_BLOCKED",
                    guard.idempotentHit() ? null : shortCircuit));
            return shortCircuit;
        }

        Map<String, String> extraHeaders = (guard.idempotencyKey() != null && !guard.idempotencyKey().isBlank())
                ? Map.of("Idempotency-Key", guard.idempotencyKey())
                : null;
        try {
            IntegrationInvokeRequest invokeReq = new IntegrationInvokeRequest(
                    ctx.tenantId(),
                    ep.endpointCode(),
                    IntegrationCallerModule.AGENT.name(),
                    ctx.runId(),
                    params,
                    extraHeaders
            );
            R<IntegrationInvokeResponse> resp = integrationClient.invoke(invokeReq);
            long durationMs = System.currentTimeMillis() - startMs;
            IntegrationInvokeResponse data = resp != null ? resp.data() : null;
            boolean ok = data != null && data.success();
            String formattedOutput = formatInvokeResult(ep, data);
            toolExecutionGuard.afterExecute(guard.recordId(), ok, formattedOutput);

            emitStep(ctx.onThoughtStep(), Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.TOOL.name(),
                    "title", ok
                            ? "业务接口调用成功: " + ep.endpointName() + "（" + durationMs + "ms）"
                            : "业务接口返回失败: " + ep.endpointName(),
                    "status", ok ? TraceStatus.SUCCESS.name() : TraceStatus.ERROR.name()
            ));
            recordToolCall(ctx.onToolCallRecord(), new AiToolCallRecord(
                    ep.endpointCode(), ok, durationMs, truncate(formattedOutput, 300)));
            String errMessage = ok ? null : (data != null ? data.errorMessage() : "业务接口未返回有效响应");
            reportToolAudit(new ToolAuditCommand(ctx, ep, toolName, params, formattedOutput, ok, durationMs, riskLevel, errMessage));
            recordToolSpan(new ToolSpanCommand(ctx, ep, toolName, params, formattedOutput,
                    ok ? TraceStatus.SUCCESS : TraceStatus.ERROR, startedAt, durationMs, false,
                    ok ? null : "INTEGRATION_ERROR", errMessage));
            return formattedOutput;
        } catch (Exception ex) {
            long durationMs = System.currentTimeMillis() - startMs;
            String errMsg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            toolExecutionGuard.afterExecute(guard.recordId(), false, errMsg);
            log.warn("业务工具「{}」执行失败: {}", ep.endpointCode(), errMsg);
            emitStep(ctx.onThoughtStep(), Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.TOOL.name(),
                    "title", "业务接口调用异常: " + ep.endpointName(),
                    "status", TraceStatus.ERROR.name()
            ));
            recordToolCall(ctx.onToolCallRecord(), new AiToolCallRecord(
                    ep.endpointCode(), false, durationMs, truncate(errMsg, 300)));
            reportToolAudit(new ToolAuditCommand(ctx, ep, toolName, params, null, false, durationMs,
                    AuditRiskLevel.HIGH, errMsg));
            recordToolSpan(new ToolSpanCommand(ctx, ep, toolName, params, null, TraceStatus.ERROR,
                    startedAt, durationMs, false, "TOOL_EXCEPTION", errMsg));
            return "业务接口「" + ep.endpointName() + "」调用失败，请稍后重试或联系管理员检查接口状态";
        }
    }

    /**
     * 评测沙箱严格参数校验：拒绝无效 JSON 与缺失工具声明的必填参数。
     *
     * @param ep        外部业务接口摘要
     * @param toolInput 大模型传入的原始工具入参
     * @return 校验结果（包含是否合法、解析后的参数映射及错误信息）
     */
    private DryRunValidationResult validateDryRunToolInput(IntegrationEndpointSummary ep, String toolInput) {
        Map<String, Object> parsed;
        if (toolInput == null || toolInput.isBlank()) {
            parsed = Map.of();
        } else {
            try {
                Map<String, Object> map = objectMapper.readValue(toolInput, new TypeReference<Map<String, Object>>() {});
                if (map == null) {
                    return new DryRunValidationResult(false, Map.of(), "工具入参必须为合法 JSON 对象");
                }
                parsed = map;
            } catch (Exception ex) {
                return new DryRunValidationResult(false, Map.of(), "工具入参不是合法 JSON 对象: " + ex.getMessage());
            }
        }
        if (ep.paramNames() != null && !ep.paramNames().isEmpty()) {
            for (String requiredParam : ep.paramNames()) {
                if (requiredParam == null || requiredParam.isBlank()) {
                    continue;
                }
                String key = requiredParam.trim();
                Object val = parsed.get(key);
                if (val == null || (val instanceof String s && s.isBlank())) {
                    return new DryRunValidationResult(false, parsed, "工具入参缺少必填字段: " + key);
                }
            }
        }
        return new DryRunValidationResult(true, parsed, null);
    }

    /**
     * 构造评测沙箱模拟参数校验失败返回载荷。
     *
     * @param ep           外部业务接口摘要
     * @param errorMessage 校验失败原因
     * @return JSON 格式的校验失败响应文本
     */
    private String serializeSimulatedValidationError(IntegrationEndpointSummary ep, String errorMessage) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("simulated", true);
        payload.put("valid", false);
        payload.put("endpointCode", ep.endpointCode());
        payload.put("error", errorMessage != null ? errorMessage : "参数校验失败");
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            return "{\"simulated\":true,\"valid\":false,\"endpointCode\":\"" + ep.endpointCode() + "\"}";
        }
    }

    private record DryRunValidationResult(boolean valid, Map<String, Object> parsedParams, String errorMessage) {}

    /**
     * 构造评测沙箱模拟工具返回载荷（不包含真实外部调用）。
     *
     * @param ep     外部业务接口摘要
     * @param params 已校验的工具入参映射
     * @return JSON 格式的模拟执行响应文本
     */
    private String serializeSimulatedToolOutput(IntegrationEndpointSummary ep, Map<String, Object> params) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("simulated", true);
        payload.put("valid", true);
        payload.put("endpointCode", ep.endpointCode());
        payload.put("httpMethod", ep.httpMethod());
        payload.put("validatedParamKeys", params != null ? List.copyOf(params.keySet()) : List.of());
        payload.put("message", "评测沙箱已校验参数并模拟执行，未触发真实外部业务接口调用");
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            log.warn("序列化模拟工具输出失败: endpointCode={}, reason={}", ep.endpointCode(), ex.getMessage());
            return "{\"simulated\":true,\"endpointCode\":\"" + ep.endpointCode() + "\"}";
        }
    }

    /** 工具 Span 记录命令对象。 */
    private record ToolSpanCommand(
            ToolBuildContext ctx,
            IntegrationEndpointSummary ep,
            String toolName,
            Map<String, Object> params,
            String outputText,
            TraceStatus status,
            OffsetDateTime startedAt,
            long durationMs,
            boolean idempotentHit,
            String errorCode,
            String errorMessage
    ) {}

    /**
     * 记录工具调用层级化 Span。
     *
     * @param cmd 工具 Span 记录命令
     */
    private void recordToolSpan(ToolSpanCommand cmd) {
        UserContext user = UserContextHolder.get();
        UUID orgId = user != null ? user.activeOrgUuid() : null;
        traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                null, null, cmd.ctx().runId(), cmd.ctx().traceId(),
                cmd.ctx().tenantId(), orgId,
                TraceSpanType.TOOL_CALL,
                "业务工具: " + cmd.ep().endpointName(),
                cmd.status(),
                cmd.startedAt(), OffsetDateTime.now(), cmd.durationMs(), null,
                null, null, 0L, 0L, 0L, BigDecimal.ZERO,
                cmd.ep().endpointCode(), cmd.idempotentHit(), null,
                cmd.errorCode(), cmd.errorMessage(),
                cmd.params(),
                cmd.outputText() != null ? Map.of("result", cmd.outputText()) : Map.of(),
                Map.of("toolName", cmd.toolName(), "systemCode", String.valueOf(cmd.ep().systemCode()),
                        "httpMethod", String.valueOf(cmd.ep().httpMethod()))
        ));
    }

    /**
     * 记录高危工具 HITL 人工审批 Span。
     *
     * @param ctx    动态业务工具构建上下文
     * @param ep     外部业务接口摘要
     * @param params 工具调用入参映射
     * @param meta   人工审批轨迹元数据
     */
    private void recordHitlSpan(ToolBuildContext ctx, IntegrationEndpointSummary ep,
                                Map<String, Object> params, ToolExecutionGuard.HitlTraceMeta meta) {
        UserContext user = UserContextHolder.get();
        UUID orgId = user != null ? user.activeOrgUuid() : null;
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("approved", meta.approved());
        output.put("operator", meta.operator() != null ? meta.operator() : "");
        output.put("reason", meta.reason() != null ? meta.reason() : "");
        output.put("waitMs", meta.waitMs());
        traceRecorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                null, null, ctx.runId(), ctx.traceId(),
                ctx.tenantId(), orgId,
                TraceSpanType.HITL_APPROVAL,
                "人工审批: " + ep.endpointName(),
                meta.approved() ? TraceStatus.SUCCESS : TraceStatus.BLOCKED,
                meta.startedAt(), meta.endedAt(), meta.waitMs(), null,
                null, null, 0L, 0L, 0L, BigDecimal.ZERO,
                ep.endpointCode(), false, null,
                meta.approved() ? null : "HITL_REJECTED",
                meta.approved() ? null : meta.reason(),
                params, output,
                Map.of("httpMethod", String.valueOf(ep.httpMethod()))
        ));
    }

    /** 业务工具调用审计上报参数对象。 */
    private record ToolAuditCommand(
            ToolBuildContext ctx,
            IntegrationEndpointSummary ep,
            String toolName,
            Map<String, Object> params,
            String resultText,
            boolean success,
            long durationMs,
            AuditRiskLevel riskLevel,
            String errorMessage
    ) {}

    /**
     * 上报工具调用审计事件至审计中心。
     *
     * @param cmd 业务工具调用审计上报参数
     */
    private void reportToolAudit(ToolAuditCommand cmd) {
        ToolBuildContext ctx = cmd.ctx();
        IntegrationEndpointSummary ep = cmd.ep();
        try {
            auditReporter.recordAgentEvent(new AgentAuditEventRequest(
                    ctx.tenantId(),
                    ctx.sessionId(),
                    ctx.runId(),
                    "tool-" + ep.endpointCode(),
                    AgentAuditEventType.TOOL_CALL.name(),
                    ctx.traceId(),
                    ctx.actorId(),
                    ctx.actorName(),
                    ctx.agentCode(),
                    null, null, null, null,
                    cmd.toolName() + "(" + ep.endpointCode() + ")",
                    cmd.params(),
                    cmd.resultText() != null ? truncate(cmd.resultText(), 1000) : null,
                    cmd.riskLevel(),
                    null, null,
                    Map.of("systemCode", ep.systemCode(), "httpMethod", String.valueOf(ep.httpMethod())),
                    0, 0, 0, BigDecimal.ZERO, cmd.durationMs(),
                    cmd.success() ? AuditStatus.SUCCESS : AuditStatus.FAILED,
                    cmd.errorMessage(),
                    null, null, null, null,
                    null, false, null,
                    null, null
            ));
        } catch (Exception ex) {
            log.warn("上报业务工具调用审计事件失败: endpointCode={}, reason={}", ep.endpointCode(), ex.getMessage());
        }
    }

    /**
     * 校验当前用户角色是否满足工具资产白名单限制。
     * <p>
     * 采用 Fail-Closed 策略：当授权映射拉取失败（{@code grantMap == null}）时，非管理员一律拒绝挂载。
     */
    boolean isRoleAuthorized(IntegrationEndpointSummary ep,
                             Map<String, List<String>> grantMap,
                             Set<String> userRoles,
                             boolean isAdmin) {
        if (isAdmin) {
            return true;
        }
        if (grantMap == null) {
            return false;
        }
        if (grantMap.isEmpty()) {
            return true;
        }
        List<String> granted = grantMap.get(ep.endpointCode());
        if (granted == null && ep.id() != null) {
            granted = grantMap.get(ep.id().toString());
        }
        if (granted == null || granted.isEmpty()) {
            return true;
        }
        if (userRoles == null || userRoles.isEmpty()) {
            return false;
        }
        return granted.stream().anyMatch(userRoles::contains);
    }

    /**
     * 拉取租户启用中的外部接口列表（失败降级返回空列表并记录告警）。
     *
     * @param tenantId 租户标识
     * @return 已启用的外部接口摘要列表
     */
    private List<IntegrationEndpointSummary> fetchEnabledEndpoints(String tenantId) {
        try {
            R<List<IntegrationEndpointSummary>> resp = integrationClient.listEnabledEndpoints(tenantId);
            return resp != null && resp.data() != null ? resp.data() : List.of();
        } catch (Exception ex) {
            log.warn("查询租户启用外部接口列表失败，跳过业务工具挂载: tenantId={}, reason={}", tenantId, ex.getMessage());
            return List.of();
        }
    }

    /**
     * 拉取租户 TOOL 类型角色授权映射（查询失败返回 {@code null} 触发 Fail-Closed 拦截）。
     *
     * @param tenantId 租户标识
     * @return 工具标识到允许角色集合的映射；查询异常时返回 {@code null}
     */
    private Map<String, List<String>> fetchToolGrantMap(String tenantId) {
        try {
            R<Map<String, List<String>>> resp = agentAppInternalClient.listAssetGrantMap(AssetType.TOOL.name(), tenantId);
            if (resp == null || resp.data() == null) {
                return Map.of();
            }
            return resp.data();
        } catch (Exception ex) {
            log.warn("查询业务工具角色授权映射失败，按 Fail-Closed 策略拒绝非管理员挂载: tenantId={}, reason={}",
                    tenantId, ex.getMessage());
            return null;
        }
    }

    /** 将外部接口编码清洗为符合各模型 Function Calling 规范的工具名。 */
    public static String toSafeToolName(String endpointCode) {
        String sanitized = endpointCode == null ? "tool"
                : endpointCode.trim().replaceAll("[^a-zA-Z0-9_]", "_");
        if (sanitized.isBlank()) {
            sanitized = "tool";
        }
        String full = TOOL_NAME_PREFIX + sanitized;
        return full.length() > 60 ? full.substring(0, 60) : full;
    }

    /**
     * 构造面向大模型的业务工具语义描述（不泄露任何底层基础设施名称）。
     *
     * @param ep 外部业务接口摘要
     * @return 工具语义描述文本
     */
    private String buildToolDescription(IntegrationEndpointSummary ep) {
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(ep.systemName()).append("] ").append(ep.endpointName());
        if (ep.description() != null && !ep.description().isBlank()) {
            sb.append("：").append(ep.description().trim());
        }
        if (ep.paramNames() != null && !ep.paramNames().isEmpty()) {
            sb.append("（支持参数：").append(String.join(", ", ep.paramNames())).append("）");
        }
        return sb.toString();
    }

    /**
     * 根据接口模板参数名称自动生成标准 JSON Schema。
     *
     * @param paramNames 接口参数名列表
     * @return JSON Schema 字符串
     */
    private String buildInputSchemaJson(List<String> paramNames) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        Map<String, Object> properties = new LinkedHashMap<>();
        if (paramNames != null && !paramNames.isEmpty()) {
            for (String p : paramNames) {
                Map<String, Object> propDef = new LinkedHashMap<>();
                propDef.put("type", "string");
                propDef.put("description", "业务接口参数 " + p);
                properties.put(p, propDef);
            }
            schema.put("properties", properties);
            schema.put("required", paramNames);
        } else {
            schema.put("properties", properties);
            schema.put("additionalProperties", true);
        }
        try {
            return objectMapper.writeValueAsString(schema);
        } catch (Exception ex) {
            log.warn("序列化业务工具输入 JSON Schema 失败: {}", ex.getMessage());
            return "{\"type\":\"object\",\"properties\":{}}";
        }
    }

    /**
     * 解析大模型传入的 JSON 字符串参数。
     *
     * @param toolInput 原始 JSON 参数文本
     * @return 解析后的键值参数映射，解析失败或为空时返回空映射
     */
    private Map<String, Object> parseToolInput(String toolInput) {
        if (toolInput == null || toolInput.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(toolInput, new TypeReference<Map<String, Object>>() {});
            return parsed != null ? parsed : Map.of();
        } catch (Exception ex) {
            log.warn("解析业务工具 JSON 入参失败，将按空参数执行: input={}, reason={}", truncate(toolInput, 200), ex.getMessage());
            return Map.of();
        }
    }

    /**
     * 格式化外部业务接口返回结果为便于大模型理解的文本。
     *
     * @param ep   外部业务接口摘要
     * @param data 外部接口调用响应
     * @return 格式化且长度受控的结果文本
     */
    private String formatInvokeResult(IntegrationEndpointSummary ep, IntegrationInvokeResponse data) {
        if (data == null) {
            return "业务接口「" + ep.endpointName() + "」未返回有效响应。";
        }
        if (!data.success()) {
            String err = data.errorMessage() != null && !data.errorMessage().isBlank()
                    ? data.errorMessage() : ("HTTP " + data.statusCode());
            return "业务接口「" + ep.endpointName() + "」调用失败：" + err;
        }
        try {
            if (data.extractedData() != null && !data.extractedData().isEmpty()) {
                return truncate(objectMapper.writeValueAsString(data.extractedData()), MAX_RESULT_CHARS);
            }
        } catch (Exception ex) {
            log.debug("序列化业务接口提取结果失败: {}", ex.getMessage());
        }
        String raw = data.rawBody() != null ? data.rawBody().trim() : "";
        return raw.isEmpty() ? "调用成功（无返回正文）" : truncate(raw, MAX_RESULT_CHARS);
    }

    /**
     * 根据 HTTP 方法评估工具调用审计风险等级。
     *
     * @param httpMethod HTTP 请求方法
     * @return 对应的审计风险等级
     */
    private AuditRiskLevel resolveToolRiskLevel(String httpMethod) {
        if (httpMethod == null || "GET".equalsIgnoreCase(httpMethod.trim())) {
            return AuditRiskLevel.LOW;
        }
        String m = httpMethod.trim().toUpperCase(Locale.ROOT);
        if ("DELETE".equals(m)) {
            return AuditRiskLevel.HIGH;
        }
        return AuditRiskLevel.MEDIUM;
    }

    /**
     * 安全推送思考步骤事件。
     *
     * @param callback 思考步骤回调（为空时忽略）
     * @param step     思考步骤事件载荷
     */
    private void emitStep(Consumer<Map<String, Object>> callback, Map<String, Object> step) {
        if (callback != null) {
            callback.accept(step);
        }
    }

    /**
     * 安全记录工具调用摘要。
     *
     * @param callback 工具调用记录回调（为空时忽略）
     * @param record   单次工具调用记录
     */
    private void recordToolCall(Consumer<AiToolCallRecord> callback, AiToolCallRecord record) {
        if (callback != null) {
            callback.accept(record);
        }
    }

    /**
     * 截断超长文本避免撑爆模型上下文或审计表字段。
     *
     * @param text     原始文本
     * @param maxChars 允许保留的最大字符数
     * @return 截断后的文本
     */
    private String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "...(已截断)";
    }
}
