package com.cudx.cloud.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditArchiveLogMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AgentAuditEventRequest;
import com.cudx.cloud.common.audit.AuditActorType;
import com.cudx.cloud.common.audit.AuditDiffUtil;
import com.cudx.cloud.common.audit.AuditHashUtil;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.DataChangeAuditRequest;
import com.cudx.cloud.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Slf4j
@Service
public class AuditServiceImpl implements AuditService {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<AuditDiffUtil.FieldDiff>> DIFF_LIST_TYPE = new TypeReference<>() {};

    private final AuditDataChangeMapper dataChangeMapper;
    private final AuditAgentTraceMapper agentTraceMapper;
    private final AuditAlertMapper alertMapper;
    private final AuditArchiveLogMapper archiveLogMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    private final Object dataChangeChainLock = new Object();
    private final Object agentTraceChainLock = new Object();

    @Value("${cudx.audit.hot-retention-days:90}")
    private int hotRetentionDays;

    @Value("${cudx.audit.archive-dir:./data/audit-archives}")
    private String archiveDir;

    @Value("${cudx.audit.alert.session-token-spike-threshold:50000}")
    private long sessionTokenSpikeThreshold;

    @Value("${cudx.audit.alert.tool-failure-window-minutes:10}")
    private int toolFailureWindowMinutes;

    @Value("${cudx.audit.alert.tool-failure-threshold:5}")
    private long toolFailureThreshold;

    @Value("${cudx.audit.alert.guardrail-window-minutes:10}")
    private int guardrailWindowMinutes;

    @Value("${cudx.audit.alert.guardrail-threshold:3}")
    private long guardrailThreshold;

    public AuditServiceImpl(
            AuditDataChangeMapper dataChangeMapper,
            AuditAgentTraceMapper agentTraceMapper,
            AuditAlertMapper alertMapper,
            AuditArchiveLogMapper archiveLogMapper,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.dataChangeMapper = dataChangeMapper;
        this.agentTraceMapper = agentTraceMapper;
        this.alertMapper = alertMapper;
        this.archiveLogMapper = archiveLogMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UUID recordDataChange(DataChangeAuditRequest request) {
        if (request == null || !hasText(request.bizModule()) || !hasText(request.bizTable()) || !hasText(request.action())) {
            throw BusinessException.badRequest("数据变更审计缺少必填字段（bizModule / bizTable / action）");
        }

        Map<String, Object> beforeMap = AuditSanitizer.sanitizeMap(request.beforeData());
        Map<String, Object> afterMap = AuditSanitizer.sanitizeMap(request.afterData());
        List<AuditDiffUtil.FieldDiff> diffs = (request.changedFields() != null && !request.changedFields().isEmpty())
                ? request.changedFields()
                : AuditDiffUtil.diff(beforeMap, afterMap);

        String beforeJson = toJson(beforeMap);
        String afterJson = toJson(afterMap);
        String diffsJson = toJson(diffs);

        synchronized (dataChangeChainLock) {
            String prevHash = latestDataChangeHash();
            UUID id = UUID.randomUUID();
            AuditDataChangeEntity entity = new AuditDataChangeEntity();
            entity.setId(id);
            entity.setTenantId(defaultIfBlank(request.tenantId(), "default"));
            entity.setBizModule(request.bizModule().trim());
            entity.setBizTable(request.bizTable().trim());
            entity.setBizId(request.bizId());
            entity.setAction(request.action().trim().toUpperCase(Locale.ROOT));
            entity.setActorType(defaultIfBlank(request.actorType(), AuditActorType.USER.name()).toUpperCase(Locale.ROOT));
            entity.setActorId(request.actorId());
            entity.setActorName(defaultIfBlank(request.actorName(), "system"));
            entity.setActorRole(request.actorRole());
            entity.setTraceId(defaultIfBlank(request.traceId(), "N/A"));
            entity.setSessionId(request.sessionId());
            entity.setClientIp(request.clientIp());
            entity.setRequestUri(request.requestUri());
            entity.setBeforeData(beforeJson);
            entity.setAfterData(afterJson);
            entity.setChangedFields(diffsJson);
            entity.setReason(request.reason());
            entity.setTicketNo(request.ticketNo());
            entity.setPrevHash(prevHash);
            entity.setRecordHash(computeDataChangeHash(entity));
            entity.setArchived(false);
            entity.setCreatedAt(OffsetDateTime.now());
            dataChangeMapper.insert(entity);
            return id;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UUID recordAgentEvent(AgentAuditEventRequest request) {
        if (request == null || !hasText(request.stepType())) {
            throw BusinessException.badRequest("Agent 审计事件缺少必填字段（stepType）");
        }

        String toolArgsJson = toJson(AuditSanitizer.sanitizeMap(request.toolArgs()));
        String modelParamsJson = toJson(AuditSanitizer.sanitizeMap(request.modelParams()));

        AuditAgentTraceEntity entity;
        synchronized (agentTraceChainLock) {
            String prevHash = latestAgentTraceHash();
            UUID id = UUID.randomUUID();
            entity = new AuditAgentTraceEntity();
            entity.setId(id);
            entity.setTenantId(defaultIfBlank(request.tenantId(), "default"));
            entity.setSessionId(request.sessionId());
            entity.setTurnId(request.turnId());
            entity.setStepId(defaultIfBlank(request.stepId(), UUID.randomUUID().toString()));
            entity.setStepType(request.stepType().trim().toUpperCase(Locale.ROOT));
            entity.setTraceId(defaultIfBlank(request.traceId(), "N/A"));
            entity.setActorId(request.actorId());
            entity.setActorName(defaultIfBlank(request.actorName(), "anonymous"));
            entity.setAgentName(defaultIfBlank(request.agentName(), "cudx-agent"));
            entity.setSourceAgent(request.sourceAgent());
            entity.setTargetAgent(request.targetAgent());
            entity.setHandoffSummary(request.handoffSummary());
            entity.setHandoffStatus(request.handoffStatus());
            entity.setToolName(request.toolName());
            entity.setToolArgs(toolArgsJson);
            entity.setToolResult(AuditSanitizer.truncate(request.toolResult(), 4000));
            entity.setRiskLevel(defaultIfBlank(request.riskLevel(), AuditRiskLevel.LOW.name()).toUpperCase(Locale.ROOT));
            entity.setModelName(request.modelName());
            entity.setPromptVersion(request.promptVersion());
            entity.setModelParams(modelParamsJson);
            entity.setInputTokens(request.inputTokens() != null ? request.inputTokens() : 0);
            entity.setOutputTokens(request.outputTokens() != null ? request.outputTokens() : 0);
            int totalTokens = request.totalTokens() != null
                    ? request.totalTokens()
                    : (entity.getInputTokens() + entity.getOutputTokens());
            entity.setTotalTokens(totalTokens);
            entity.setEstimatedCost(request.estimatedCost() != null ? request.estimatedCost() : BigDecimal.ZERO);
            entity.setLatencyMs(request.latencyMs() != null ? request.latencyMs() : 0L);
            entity.setStatus(defaultIfBlank(request.status(), "SUCCESS").toUpperCase(Locale.ROOT));
            entity.setErrorMessage(AuditSanitizer.truncate(request.errorMessage(), 1000));
            entity.setApprovalStatus(request.approvalStatus());
            entity.setApproverId(request.approverId());
            entity.setApproverName(request.approverName());
            entity.setApprovalComment(request.approvalComment());
            entity.setGuardrailType(request.guardrailType());
            entity.setBlocked(Boolean.TRUE.equals(request.blocked()));
            entity.setGuardrailDetail(request.guardrailDetail());
            entity.setInputSummary(AuditSanitizer.truncate(request.inputSummary(), 2000));
            entity.setOutputSummary(AuditSanitizer.truncate(request.outputSummary(), 4000));
            entity.setPrevHash(prevHash);
            entity.setRecordHash(computeAgentTraceHash(entity));
            entity.setArchived(false);
            entity.setCreatedAt(OffsetDateTime.now());
            agentTraceMapper.insert(entity);
        }

        // 实时异常告警检测
        evaluateRealtimeAlerts(entity);
        return entity.getId();
    }

    @Override
    public PageResult<DataChangeView> queryDataChanges(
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
    ) {
        int safePage = Math.max(pageNum, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 200);
        LambdaQueryWrapper<AuditDataChangeEntity> wrapper = buildDataChangeQuery(
                bizModule, bizTable, bizId, action, actorType, actorName, traceId, startTime, endTime);
        Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<DataChangeView> records = page.getRecords().stream().map(this::toDataChangeView).toList();
        return PageResult.of(records, page.getTotal(), safePage, safeSize);
    }

    @Override
    public PageResult<AgentTraceView> queryAgentTraces(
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
    ) {
        int safePage = Math.max(pageNum, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 200);
        LambdaQueryWrapper<AuditAgentTraceEntity> wrapper = buildAgentTraceQuery(
                sessionId, traceId, stepType, riskLevel, modelName, actorName, blocked, startTime, endTime);
        Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<AgentTraceView> records = page.getRecords().stream().map(this::toAgentTraceView).toList();
        return PageResult.of(records, page.getTotal(), safePage, safeSize);
    }

    @Override
    public List<AgentTraceView> getSessionTimeline(String sessionId) {
        if (!hasText(sessionId)) {
            throw BusinessException.badRequest("sessionId 不能为空");
        }
        List<AuditAgentTraceEntity> list = agentTraceMapper.selectList(
                new LambdaQueryWrapper<AuditAgentTraceEntity>()
                        .eq(AuditAgentTraceEntity::getSessionId, sessionId.trim())
                        .orderByAsc(AuditAgentTraceEntity::getSeqNo)
        );
        return list.stream().map(this::toAgentTraceView).toList();
    }

    @Override
    public DashboardStats getDashboardStats() {
        long totalDataChanges = dataChangeMapper.selectCount(null);
        OffsetDateTime todayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime();
        long todayDataChanges = dataChangeMapper.selectCount(
                new LambdaQueryWrapper<AuditDataChangeEntity>().ge(AuditDataChangeEntity::getCreatedAt, todayStart)
        );
        long totalAgentSteps = agentTraceMapper.selectCount(null);

        Long tokenSum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(total_tokens), 0) FROM audit_center.audit_agent_trace", Long.class);
        BigDecimal costSum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(estimated_cost), 0) FROM audit_center.audit_agent_trace", BigDecimal.class);

        long highRiskOrBlocked = agentTraceMapper.selectCount(
                new LambdaQueryWrapper<AuditAgentTraceEntity>()
                        .and(w -> w.eq(AuditAgentTraceEntity::getBlocked, true)
                                .or().in(AuditAgentTraceEntity::getRiskLevel, List.of("HIGH", "CRITICAL")))
        );
        long openAlerts = alertMapper.selectCount(
                new LambdaQueryWrapper<AuditAlertEntity>().eq(AuditAlertEntity::getStatus, "OPEN")
        );

        Map<String, Long> stepDist = new LinkedHashMap<>();
        jdbcTemplate.query(
                "SELECT step_type, COUNT(*) AS cnt FROM audit_center.audit_agent_trace GROUP BY step_type ORDER BY cnt DESC",
                rs -> {
                    stepDist.put(rs.getString("step_type"), rs.getLong("cnt"));
                }
        );

        Map<String, Long> riskDist = new LinkedHashMap<>();
        jdbcTemplate.query(
                "SELECT risk_level, COUNT(*) AS cnt FROM audit_center.audit_agent_trace GROUP BY risk_level",
                rs -> {
                    riskDist.put(rs.getString("risk_level"), rs.getLong("cnt"));
                }
        );

        return new DashboardStats(
                totalDataChanges,
                todayDataChanges,
                totalAgentSteps,
                tokenSum != null ? tokenSum : 0L,
                costSum != null ? costSum : BigDecimal.ZERO,
                highRiskOrBlocked,
                openAlerts,
                hotRetentionDays,
                stepDist,
                riskDist
        );
    }

    @Override
    public IntegrityVerifyResult verifyIntegrity() {
        IntegrityChainReport dcReport = verifyDataChangeChain();
        IntegrityChainReport atReport = verifyAgentTraceChain();
        return new IntegrityVerifyResult(
                dcReport.intact() && atReport.intact(),
                OffsetDateTime.now(),
                dcReport,
                atReport
        );
    }

    @Override
    public PageResult<AuditAlertEntity> queryAlerts(String status, String alertType, int pageNum, int pageSize) {
        int safePage = Math.max(pageNum, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        LambdaQueryWrapper<AuditAlertEntity> wrapper = new LambdaQueryWrapper<AuditAlertEntity>()
                .eq(hasText(status), AuditAlertEntity::getStatus, status)
                .eq(hasText(alertType), AuditAlertEntity::getAlertType, alertType)
                .orderByDesc(AuditAlertEntity::getCreatedAt);
        Page<AuditAlertEntity> page = alertMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), safePage, safeSize);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuditAlertEntity handleAlert(UUID alertId, String status, String comment, String handledBy) {
        AuditAlertEntity alert = alertMapper.selectById(alertId);
        if (alert == null) {
            throw BusinessException.notFound("告警记录不存在");
        }
        String normalized = defaultIfBlank(status, "ACKNOWLEDGED").toUpperCase(Locale.ROOT);
        if (!List.of("ACKNOWLEDGED", "RESOLVED", "IGNORED").contains(normalized)) {
            throw BusinessException.badRequest("无效的告警处理状态：" + status);
        }
        alert.setStatus(normalized);
        alert.setHandledBy(defaultIfBlank(handledBy, "admin"));
        alert.setHandledComment(comment);
        alert.setHandledAt(OffsetDateTime.now());
        alertMapper.updateById(alert);
        return alert;
    }

    @Override
    public List<AuditArchiveLogEntity> listArchiveLogs() {
        return archiveLogMapper.selectList(
                new LambdaQueryWrapper<AuditArchiveLogEntity>().orderByDesc(AuditArchiveLogEntity::getCreatedAt)
        );
    }

    @Scheduled(cron = "0 30 2 * * ?")
    public void scheduledArchive() {
        try {
            runArchive(hotRetentionDays, "scheduled-job");
        } catch (Exception ex) {
            log.error("Scheduled audit archive failed: {}", ex.getMessage(), ex);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<AuditArchiveLogEntity> runArchive(Integer retentionDays, String triggeredBy) {
        int days = (retentionDays != null && retentionDays > 0) ? retentionDays : hotRetentionDays;
        OffsetDateTime cutoff = OffsetDateTime.now().minusDays(days);
        String operator = defaultIfBlank(triggeredBy, "system");
        List<AuditArchiveLogEntity> logs = new ArrayList<>();

        logs.add(archiveDataChangesBefore(cutoff, operator));
        logs.add(archiveAgentTracesBefore(cutoff, operator));
        return logs;
    }

    @Override
    public ExportPayload exportDataChanges(
            String format,
            String bizModule,
            String action,
            String actorName,
            String traceId,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            String exporter
    ) {
        LambdaQueryWrapper<AuditDataChangeEntity> wrapper = buildDataChangeQuery(
                bizModule, null, null, action, null, actorName, traceId, startTime, endTime);
        Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(new Page<>(1, 5000), wrapper);
        List<DataChangeView> rows = page.getRecords().stream().map(this::toDataChangeView).toList();
        return buildWatermarkedExport("data-changes", format, exporter, rows, true);
    }

    @Override
    public ExportPayload exportAgentTraces(
            String format,
            String sessionId,
            String traceId,
            String stepType,
            String riskLevel,
            Boolean blocked,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            String exporter
    ) {
        LambdaQueryWrapper<AuditAgentTraceEntity> wrapper = buildAgentTraceQuery(
                sessionId, traceId, stepType, riskLevel, null, null, blocked, startTime, endTime);
        Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(new Page<>(1, 5000), wrapper);
        List<AgentTraceView> rows = page.getRecords().stream().map(this::toAgentTraceView).toList();
        return buildWatermarkedExport("agent-traces", format, exporter, rows, false);
    }

    // ==================== 内部辅助方法 ====================

    private void evaluateRealtimeAlerts(AuditAgentTraceEntity event) {
        try {
            // 1. 高频工具调用失败告警
            if (("TOOL_CALL".equals(event.getStepType()) || "MCP_CALL".equals(event.getStepType()))
                    && !"SUCCESS".equalsIgnoreCase(event.getStatus())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(toolFailureWindowMinutes);
                long failCount = agentTraceMapper.selectCount(
                        new LambdaQueryWrapper<AuditAgentTraceEntity>()
                                .in(AuditAgentTraceEntity::getStepType, List.of("TOOL_CALL", "MCP_CALL"))
                                .ne(AuditAgentTraceEntity::getStatus, "SUCCESS")
                                .ge(AuditAgentTraceEntity::getCreatedAt, windowStart)
                );
                if (failCount >= toolFailureThreshold) {
                    createAlertIfAbsent("TOOL_FAILURE_SPIKE", "HIGH",
                            "高频工具调用失败告警",
                            String.format("近 %d 分钟内工具/MCP 调用累计失败 %d 次（最新工具：%s，错误：%s）",
                                    toolFailureWindowMinutes, failCount, event.getToolName(), event.getErrorMessage()),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart);
                }
            }

            // 2. 单次会话 Token 异常飙升告警
            if (hasText(event.getSessionId()) && event.getTotalTokens() != null && event.getTotalTokens() > 0) {
                Long sessionTokens = jdbcTemplate.queryForObject(
                        "SELECT COALESCE(SUM(total_tokens), 0) FROM audit_center.audit_agent_trace WHERE session_id = ?",
                        Long.class, event.getSessionId());
                if (sessionTokens != null && sessionTokens >= sessionTokenSpikeThreshold) {
                    OffsetDateTime recent = OffsetDateTime.now().minusHours(1);
                    createAlertIfAbsent("TOKEN_SPIKE", "MEDIUM",
                            "单次会话 Token 消耗异常飙升",
                            String.format("会话 %s 累计 Token 消耗已达 %d（超过告警阈值 %d）",
                                    event.getSessionId(), sessionTokens, sessionTokenSpikeThreshold),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), recent);
                }
            }

            // 3. 安全护栏 / 连续越权拦截告警
            if (Boolean.TRUE.equals(event.getBlocked()) || "GUARDRAIL".equals(event.getStepType())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(guardrailWindowMinutes);
                long blockedCount = agentTraceMapper.selectCount(
                        new LambdaQueryWrapper<AuditAgentTraceEntity>()
                                .eq(AuditAgentTraceEntity::getBlocked, true)
                                .eq(hasText(event.getActorName()), AuditAgentTraceEntity::getActorName, event.getActorName())
                                .ge(AuditAgentTraceEntity::getCreatedAt, windowStart)
                );
                if (blockedCount >= guardrailThreshold || "CRITICAL".equalsIgnoreCase(event.getRiskLevel())) {
                    createAlertIfAbsent("GUARDRAIL_VIOLATION", "CRITICAL",
                            "安全护栏 / 越权访问拦截告警",
                            String.format("操作人 %s 近 %d 分钟内触发安全拦截 %d 次（类型：%s，详情：%s）",
                                    event.getActorName(), guardrailWindowMinutes, blockedCount,
                                    event.getGuardrailType(), event.getGuardrailDetail()),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart);
                }
            }

            // 4. 极高危操作意图或高危工具调用告警（Prompt 极高危意图 / ToolCall 破坏性调用）
            if (("USER_INPUT".equals(event.getStepType())
                    || "TOOL_CALL".equals(event.getStepType())
                    || "MCP_CALL".equals(event.getStepType()))
                    && "CRITICAL".equalsIgnoreCase(event.getRiskLevel())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(guardrailWindowMinutes);
                boolean isTool = !"USER_INPUT".equals(event.getStepType());
                createAlertIfAbsent("HIGH_RISK_INTENT", "CRITICAL",
                        isTool ? "Agent 极高危工具调用告警" : "Agent 极高危操作意图告警",
                        isTool
                                ? String.format("操作人 %s 触发极高危工具调用（工具：%s，类型：%s，详情：%s）",
                                        event.getActorName(),
                                        defaultIfBlank(event.getToolName(), "unknown"),
                                        defaultIfBlank(event.getGuardrailType(), "TOOL_CRITICAL"),
                                        defaultIfBlank(event.getGuardrailDetail(), "命中工具极高危风险规则"))
                                : String.format("操作人 %s 发起极高危指令（类型：%s，详情：%s，输入摘要：%s）",
                                        event.getActorName(),
                                        defaultIfBlank(event.getGuardrailType(), "CRITICAL_INTENT"),
                                        defaultIfBlank(event.getGuardrailDetail(), "命中极高危风险规则"),
                                        AuditSanitizer.truncate(event.getInputSummary(), 120)),
                        event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart);
            }
        } catch (Exception ex) {
            log.warn("Realtime alert evaluation failed: {}", ex.getMessage());
        }
    }

    private void createAlertIfAbsent(
            String alertType,
            String severity,
            String title,
            String detail,
            String traceId,
            String sessionId,
            String actorName,
            OffsetDateTime dedupSince
    ) {
        long existing = alertMapper.selectCount(
                new LambdaQueryWrapper<AuditAlertEntity>()
                        .eq(AuditAlertEntity::getAlertType, alertType)
                        .eq(AuditAlertEntity::getStatus, "OPEN")
                        .eq(hasText(sessionId), AuditAlertEntity::getSessionId, sessionId)
                        .ge(AuditAlertEntity::getCreatedAt, dedupSince)
        );
        if (existing > 0) {
            return;
        }
        AuditAlertEntity alert = new AuditAlertEntity();
        alert.setId(UUID.randomUUID());
        alert.setTenantId("default");
        alert.setAlertType(alertType);
        alert.setSeverity(severity);
        alert.setTitle(title);
        alert.setDetail(detail);
        alert.setTraceId(traceId);
        alert.setSessionId(sessionId);
        alert.setActorName(actorName);
        alert.setStatus("OPEN");
        alert.setCreatedAt(OffsetDateTime.now());
        alertMapper.insert(alert);
    }

    private IntegrityChainReport verifyDataChangeChain() {
        List<AuditDataChangeEntity> all = dataChangeMapper.selectList(
                new LambdaQueryWrapper<AuditDataChangeEntity>().orderByAsc(AuditDataChangeEntity::getSeqNo)
        );
        String expectedPrev = AuditHashUtil.GENESIS_HASH;
        for (AuditDataChangeEntity item : all) {
            if (!Objects.equals(expectedPrev, item.getPrevHash())) {
                return new IntegrityChainReport("audit_data_change", all.size(), false,
                        item.getId(), item.getSeqNo(), "前驱哈希断链，疑似存在记录缺失或篡改");
            }
            String recomputed = computeDataChangeHash(item);
            if (!Objects.equals(recomputed, item.getRecordHash())) {
                return new IntegrityChainReport("audit_data_change", all.size(), false,
                        item.getId(), item.getSeqNo(), "当前记录哈希不匹配，数据内容疑似被篡改");
            }
            expectedPrev = item.getRecordHash();
        }
        return new IntegrityChainReport("audit_data_change", all.size(), true, null, null, "哈希链完整无篡改");
    }

    private IntegrityChainReport verifyAgentTraceChain() {
        List<AuditAgentTraceEntity> all = agentTraceMapper.selectList(
                new LambdaQueryWrapper<AuditAgentTraceEntity>().orderByAsc(AuditAgentTraceEntity::getSeqNo)
        );
        String expectedPrev = AuditHashUtil.GENESIS_HASH;
        for (AuditAgentTraceEntity item : all) {
            if (!Objects.equals(expectedPrev, item.getPrevHash())) {
                return new IntegrityChainReport("audit_agent_trace", all.size(), false,
                        item.getId(), item.getSeqNo(), "前驱哈希断链，疑似存在记录缺失或篡改");
            }
            String recomputed = computeAgentTraceHash(item);
            if (!Objects.equals(recomputed, item.getRecordHash())) {
                return new IntegrityChainReport("audit_agent_trace", all.size(), false,
                        item.getId(), item.getSeqNo(), "当前记录哈希不匹配，数据内容疑似被篡改");
            }
            expectedPrev = item.getRecordHash();
        }
        return new IntegrityChainReport("audit_agent_trace", all.size(), true, null, null, "哈希链完整无篡改");
    }

    private String latestDataChangeHash() {
        Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<AuditDataChangeEntity>().orderByDesc(AuditDataChangeEntity::getSeqNo)
        );
        return page.getRecords().isEmpty() ? AuditHashUtil.GENESIS_HASH : page.getRecords().get(0).getRecordHash();
    }

    private String latestAgentTraceHash() {
        Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<AuditAgentTraceEntity>().orderByDesc(AuditAgentTraceEntity::getSeqNo)
        );
        return page.getRecords().isEmpty() ? AuditHashUtil.GENESIS_HASH : page.getRecords().get(0).getRecordHash();
    }

    private String computeDataChangeHash(AuditDataChangeEntity e) {
        return AuditHashUtil.computeChainHash(
                e.getPrevHash(),
                String.valueOf(e.getId()),
                e.getTenantId(),
                e.getBizModule(),
                e.getBizTable(),
                e.getBizId(),
                e.getAction(),
                e.getActorType(),
                e.getActorName(),
                e.getTraceId(),
                e.getBeforeData(),
                e.getAfterData()
        );
    }

    private String computeAgentTraceHash(AuditAgentTraceEntity e) {
        return AuditHashUtil.computeChainHash(
                e.getPrevHash(),
                String.valueOf(e.getId()),
                e.getTenantId(),
                e.getSessionId(),
                e.getTurnId(),
                e.getStepId(),
                e.getStepType(),
                e.getTraceId(),
                e.getActorName(),
                e.getToolName(),
                e.getModelName(),
                String.valueOf(e.getTotalTokens()),
                e.getStatus(),
                String.valueOf(e.getBlocked())
        );
    }

    private AuditArchiveLogEntity archiveDataChangesBefore(OffsetDateTime cutoff, String triggeredBy) {
        List<AuditDataChangeEntity> candidates = dataChangeMapper.selectList(
                new LambdaQueryWrapper<AuditDataChangeEntity>()
                        .eq(AuditDataChangeEntity::getArchived, false)
                        .lt(AuditDataChangeEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditDataChangeEntity::getSeqNo)
        );
        return writeArchiveFile("DATA_CHANGE", cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditDataChangeEntity::getId).toList();
                dataChangeMapper.update(null, new LambdaUpdateWrapper<AuditDataChangeEntity>()
                        .in(AuditDataChangeEntity::getId, ids)
                        .set(AuditDataChangeEntity::getArchived, true));
            }
        });
    }

    private AuditArchiveLogEntity archiveAgentTracesBefore(OffsetDateTime cutoff, String triggeredBy) {
        List<AuditAgentTraceEntity> candidates = agentTraceMapper.selectList(
                new LambdaQueryWrapper<AuditAgentTraceEntity>()
                        .eq(AuditAgentTraceEntity::getArchived, false)
                        .lt(AuditAgentTraceEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditAgentTraceEntity::getSeqNo)
        );
        return writeArchiveFile("AGENT_TRACE", cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditAgentTraceEntity::getId).toList();
                agentTraceMapper.update(null, new LambdaUpdateWrapper<AuditAgentTraceEntity>()
                        .in(AuditAgentTraceEntity::getId, ids)
                        .set(AuditAgentTraceEntity::getArchived, true));
            }
        });
    }

    private AuditArchiveLogEntity writeArchiveFile(
            String auditType,
            OffsetDateTime cutoff,
            List<?> records,
            String triggeredBy,
            Runnable markArchived
    ) {
        AuditArchiveLogEntity logEntity = new AuditArchiveLogEntity();
        logEntity.setId(UUID.randomUUID());
        logEntity.setAuditType(auditType);
        logEntity.setCutoffTime(cutoff);
        logEntity.setRecordCount((long) records.size());
        logEntity.setTriggeredBy(triggeredBy);
        logEntity.setCreatedAt(OffsetDateTime.now());

        if (records.isEmpty()) {
            logEntity.setStatus("SKIPPED");
            logEntity.setArchivePath("-");
            logEntity.setFileSha256("-");
            archiveLogMapper.insert(logEntity);
            return logEntity;
        }

        try {
            Path dir = Path.of(archiveDir);
            Files.createDirectories(dir);
            String filename = auditType.toLowerCase(Locale.ROOT) + "-archive-" + FILE_TS.format(OffsetDateTime.now()) + ".jsonl";
            Path target = dir.resolve(filename);
            StringBuilder sb = new StringBuilder();
            for (Object rec : records) {
                sb.append(objectMapper.writeValueAsString(rec)).append('\n');
            }
            byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
            Files.write(target, bytes);
            String sha256 = AuditHashUtil.sha256Hex(sb.toString());
            markArchived.run();

            logEntity.setArchivePath(target.toString());
            logEntity.setFileSha256(sha256);
            logEntity.setStatus("SUCCESS");
        } catch (Exception ex) {
            log.error("Archive {} failed: {}", auditType, ex.getMessage(), ex);
            logEntity.setStatus("FAILED");
            logEntity.setArchivePath(ex.getMessage());
        }
        archiveLogMapper.insert(logEntity);
        return logEntity;
    }

    private ExportPayload buildWatermarkedExport(
            String prefix,
            String format,
            String exporter,
            List<?> rows,
            boolean isDataChange
    ) {
        String safeExporter = defaultIfBlank(exporter, "unknown");
        OffsetDateTime exportedAt = OffsetDateTime.now();
        String ts = FILE_TS.format(exportedAt);
        boolean isJson = "json".equalsIgnoreCase(format);

        if (isJson) {
            Map<String, Object> envelope = new LinkedHashMap<>();
            Map<String, Object> watermark = new LinkedHashMap<>();
            watermark.put("platform", "CUDX Agent Audit Center");
            watermark.put("exportedBy", safeExporter);
            watermark.put("exportedAt", exportedAt.toString());
            watermark.put("recordCount", rows.size());
            watermark.put("notice", "CONFIDENTIAL - INTERNAL COMPLIANCE AUDIT ONLY");
            String bodyJson = toJson(rows);
            watermark.put("contentSha256", AuditHashUtil.sha256Hex(bodyJson != null ? bodyJson : "[]"));
            envelope.put("watermark", watermark);
            envelope.put("records", rows);
            byte[] bytes = toPrettyJson(envelope).getBytes(StandardCharsets.UTF_8);
            return new ExportPayload(prefix + "-" + ts + ".json", "application/json;charset=UTF-8", bytes);
        }

        // CSV with UTF-8 BOM + 合规水印头
        StringBuilder csv = new StringBuilder();
        csv.append('\uFEFF');
        csv.append("# CUDX AUDIT COMPLIANCE EXPORT | EXPORTED_BY=").append(safeExporter)
                .append(" | EXPORTED_AT=").append(exportedAt)
                .append(" | RECORDS=").append(rows.size())
                .append(" | CONFIDENTIAL\r\n");

        if (isDataChange) {
            csv.append("SeqNo,CreatedAt,BizModule,BizTable,BizId,Action,ActorType,ActorName,TraceId,ClientIp,Reason,RecordHash\r\n");
            for (Object obj : rows) {
                DataChangeView r = (DataChangeView) obj;
                csv.append(csvCell(r.seqNo())).append(',')
                        .append(csvCell(r.createdAt())).append(',')
                        .append(csvCell(r.bizModule())).append(',')
                        .append(csvCell(r.bizTable())).append(',')
                        .append(csvCell(r.bizId())).append(',')
                        .append(csvCell(r.action())).append(',')
                        .append(csvCell(r.actorType())).append(',')
                        .append(csvCell(r.actorName())).append(',')
                        .append(csvCell(r.traceId())).append(',')
                        .append(csvCell(r.clientIp())).append(',')
                        .append(csvCell(r.reason())).append(',')
                        .append(csvCell(r.recordHash())).append("\r\n");
            }
        } else {
            csv.append("SeqNo,CreatedAt,SessionId,TurnId,StepType,ActorName,ModelName,ToolName,RiskLevel,TotalTokens,EstimatedCost,LatencyMs,Status,Blocked,TraceId,RecordHash\r\n");
            for (Object obj : rows) {
                AgentTraceView r = (AgentTraceView) obj;
                csv.append(csvCell(r.seqNo())).append(',')
                        .append(csvCell(r.createdAt())).append(',')
                        .append(csvCell(r.sessionId())).append(',')
                        .append(csvCell(r.turnId())).append(',')
                        .append(csvCell(r.stepType())).append(',')
                        .append(csvCell(r.actorName())).append(',')
                        .append(csvCell(r.modelName())).append(',')
                        .append(csvCell(r.toolName())).append(',')
                        .append(csvCell(r.riskLevel())).append(',')
                        .append(csvCell(r.totalTokens())).append(',')
                        .append(csvCell(r.estimatedCost())).append(',')
                        .append(csvCell(r.latencyMs())).append(',')
                        .append(csvCell(r.status())).append(',')
                        .append(csvCell(r.blocked())).append(',')
                        .append(csvCell(r.traceId())).append(',')
                        .append(csvCell(r.recordHash())).append("\r\n");
            }
        }
        String digest = AuditHashUtil.sha256Hex(csv.toString());
        csv.append("# SHA256_CHECKSUM=").append(digest).append("\r\n");
        return new ExportPayload(prefix + "-" + ts + ".csv", "text/csv;charset=UTF-8",
                csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    private String csvCell(Object val) {
        if (val == null) return "";
        String s = String.valueOf(val).replace("\"", "\"\"");
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s + "\"";
        }
        return s;
    }

    private LambdaQueryWrapper<AuditDataChangeEntity> buildDataChangeQuery(
            String bizModule,
            String bizTable,
            String bizId,
            String action,
            String actorType,
            String actorName,
            String traceId,
            OffsetDateTime startTime,
            OffsetDateTime endTime
    ) {
        return new LambdaQueryWrapper<AuditDataChangeEntity>()
                .eq(hasText(bizModule), AuditDataChangeEntity::getBizModule, bizModule)
                .like(hasText(bizTable), AuditDataChangeEntity::getBizTable, bizTable)
                .like(hasText(bizId), AuditDataChangeEntity::getBizId, bizId)
                .eq(hasText(action), AuditDataChangeEntity::getAction, action)
                .eq(hasText(actorType), AuditDataChangeEntity::getActorType, actorType)
                .like(hasText(actorName), AuditDataChangeEntity::getActorName, actorName)
                .eq(hasText(traceId), AuditDataChangeEntity::getTraceId, traceId)
                .ge(startTime != null, AuditDataChangeEntity::getCreatedAt, startTime)
                .le(endTime != null, AuditDataChangeEntity::getCreatedAt, endTime)
                .orderByDesc(AuditDataChangeEntity::getSeqNo);
    }

    private LambdaQueryWrapper<AuditAgentTraceEntity> buildAgentTraceQuery(
            String sessionId,
            String traceId,
            String stepType,
            String riskLevel,
            String modelName,
            String actorName,
            Boolean blocked,
            OffsetDateTime startTime,
            OffsetDateTime endTime
    ) {
        return new LambdaQueryWrapper<AuditAgentTraceEntity>()
                .eq(hasText(sessionId), AuditAgentTraceEntity::getSessionId, sessionId)
                .eq(hasText(traceId), AuditAgentTraceEntity::getTraceId, traceId)
                .eq(hasText(stepType), AuditAgentTraceEntity::getStepType, stepType)
                .eq(hasText(riskLevel), AuditAgentTraceEntity::getRiskLevel, riskLevel)
                .like(hasText(modelName), AuditAgentTraceEntity::getModelName, modelName)
                .like(hasText(actorName), AuditAgentTraceEntity::getActorName, actorName)
                .eq(blocked != null, AuditAgentTraceEntity::getBlocked, blocked)
                .ge(startTime != null, AuditAgentTraceEntity::getCreatedAt, startTime)
                .le(endTime != null, AuditAgentTraceEntity::getCreatedAt, endTime)
                .orderByDesc(AuditAgentTraceEntity::getSeqNo);
    }

    private DataChangeView toDataChangeView(AuditDataChangeEntity e) {
        return new DataChangeView(
                e.getId(), e.getSeqNo(), e.getTenantId(), e.getBizModule(), e.getBizTable(), e.getBizId(),
                e.getAction(), e.getActorType(), e.getActorId(), e.getActorName(), e.getActorRole(),
                e.getTraceId(), e.getSessionId(), e.getClientIp(), e.getRequestUri(),
                fromJsonMap(e.getBeforeData()), fromJsonMap(e.getAfterData()), fromJsonDiffs(e.getChangedFields()),
                e.getReason(), e.getTicketNo(), e.getPrevHash(), e.getRecordHash(), e.getArchived(), e.getCreatedAt()
        );
    }

    private AgentTraceView toAgentTraceView(AuditAgentTraceEntity e) {
        return new AgentTraceView(
                e.getId(), e.getSeqNo(), e.getTenantId(), e.getSessionId(), e.getTurnId(), e.getStepId(),
                e.getStepType(), e.getTraceId(), e.getActorId(), e.getActorName(), e.getAgentName(),
                e.getSourceAgent(), e.getTargetAgent(), e.getHandoffSummary(), e.getHandoffStatus(),
                e.getToolName(), fromJsonMap(e.getToolArgs()), e.getToolResult(), e.getRiskLevel(),
                e.getModelName(), e.getPromptVersion(), fromJsonMap(e.getModelParams()),
                e.getInputTokens(), e.getOutputTokens(), e.getTotalTokens(), e.getEstimatedCost(),
                e.getLatencyMs(), e.getStatus(), e.getErrorMessage(),
                e.getApprovalStatus(), e.getApproverId(), e.getApproverName(), e.getApprovalComment(),
                e.getGuardrailType(), e.getBlocked(), e.getGuardrailDetail(),
                e.getInputSummary(), e.getOutputSummary(),
                e.getPrevHash(), e.getRecordHash(), e.getArchived(), e.getCreatedAt()
        );
    }

    private String toJson(Object value) {
        if (value == null) return null;
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return null;
        }
    }

    private String toPrettyJson(Object value) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private Map<String, Object> fromJsonMap(String json) {
        if (!hasText(json)) return null;
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            return null;
        }
    }

    private List<AuditDiffUtil.FieldDiff> fromJsonDiffs(String json) {
        if (!hasText(json)) return List.of();
        try {
            return objectMapper.readValue(json, DIFF_LIST_TYPE);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static boolean hasText(String val) {
        return val != null && !val.isBlank();
    }

    private static String defaultIfBlank(String val, String fallback) {
        return hasText(val) ? val.trim() : fallback;
    }
}
