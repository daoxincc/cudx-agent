package com.cudx.cloud.audit.service.impl;

import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.audit.dto.AgentTraceQuery;
import com.cudx.cloud.audit.dto.DataChangeQuery;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.enums.AuditAlertStatus;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditArchiveLogMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.common.audit.AuditActorType;
import com.cudx.cloud.common.audit.AuditDiffUtil;
import com.cudx.cloud.common.audit.AuditHashUtil;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.api.audit.dto.DataChangeAuditRequest;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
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

/**
 * 审计中心核心业务实现类。
 * <p>
 * 提供数据变更与 Agent 全链路轨迹的 Append-Only 哈希链写入、分页查询、防篡改校验、
 * 实时异常告警检测与处置、冷热分离定时归档及带水印合规导出能力。
 */
@Slf4j
@Service
public class AuditServiceImpl implements AuditService {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final CopyOptions DATA_CHANGE_COPY_OPTIONS = CopyOptions.create()
            .setIgnoreNullValue(true)
            .setIgnoreProperties("action", "actorType", "beforeData", "afterData", "changedFields");
    private static final CopyOptions AGENT_TRACE_COPY_OPTIONS = CopyOptions.create()
            .setIgnoreNullValue(true)
            .setIgnoreProperties("riskLevel", "status", "toolArgs", "modelParams");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<AuditDiffUtil.FieldDiff>> DIFF_LIST_TYPE = new TypeReference<>() {};

    private final AuditDataChangeMapper dataChangeMapper;
    private final AuditAgentTraceMapper agentTraceMapper;
    private final AuditAlertMapper alertMapper;
    private final AuditArchiveLogMapper archiveLogMapper;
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

    /**
     * 构造审计业务实现类。
     *
     * @param dataChangeMapper 数据变更审计 Mapper
     * @param agentTraceMapper Agent 审计轨迹 Mapper
     * @param alertMapper      实时异常告警 Mapper
     * @param archiveLogMapper 归档日志 Mapper
     * @param objectMapper     JSON 序列化器
     */
    public AuditServiceImpl(
            AuditDataChangeMapper dataChangeMapper,
            AuditAgentTraceMapper agentTraceMapper,
            AuditAlertMapper alertMapper,
            AuditArchiveLogMapper archiveLogMapper,
            ObjectMapper objectMapper
    ) {
        this.dataChangeMapper = dataChangeMapper;
        this.agentTraceMapper = agentTraceMapper;
        this.alertMapper = alertMapper;
        this.archiveLogMapper = archiveLogMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 追加写入数据变更审计记录，自动执行敏感字段脱敏、变更字段比对及哈希链计算。
     *
     * @param request 数据变更审计上报请求
     * @return 新建审计记录 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public UUID recordDataChange(DataChangeAuditRequest request) {
        if (request == null || !hasText(request.bizModule()) || !hasText(request.bizTable()) || request.action() == null) {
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
            UUID id = UuidV7Util.nextId();
            AuditDataChangeEntity entity = new AuditDataChangeEntity();
            CudxBeanUtil.copyProperties(request, entity, DATA_CHANGE_COPY_OPTIONS);
            entity.setId(id);
            entity.setTenantId(StrUtil.blankToDefault(request.tenantId(), TenantConstants.DEFAULT_TENANT));
            entity.setBizModule(request.bizModule().trim());
            entity.setBizTable(request.bizTable().trim());
            entity.setAction(request.action().name());
            entity.setActorType((request.actorType() != null ? request.actorType() : AuditActorType.USER).name());
            entity.setActorName(StrUtil.blankToDefault(request.actorName(), "system"));
            entity.setTraceId(StrUtil.blankToDefault(request.traceId(), "N/A"));
            entity.setBeforeData(beforeJson);
            entity.setAfterData(afterJson);
            entity.setChangedFields(diffsJson);
            entity.setExecutedSql(AuditSanitizer.truncate(request.executedSql(), 8000));
            entity.setAffectedRows(request.affectedRows());
            entity.setPrevHash(latestDataChangeHash());
            entity.setRecordHash(computeDataChangeHash(entity));
            entity.setArchived(false);
            entity.setCreatedAt(OffsetDateTime.now());
            dataChangeMapper.insert(entity);
            return id;
        }
    }

    /**
     * 追加写入 Agent 全链路审计事件，计算哈希链并触发实时异常告警评估。
     *
     * @param request Agent 审计事件上报请求
     * @return 新建审计记录 ID
     */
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
            entity = new AuditAgentTraceEntity();
            CudxBeanUtil.copyProperties(request, entity, AGENT_TRACE_COPY_OPTIONS);
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(StrUtil.blankToDefault(request.tenantId(), TenantConstants.DEFAULT_TENANT));
            entity.setStepId(StrUtil.blankToDefault(request.stepId(), UuidV7Util.nextIdString()));
            entity.setStepType(request.stepType().trim().toUpperCase(Locale.ROOT));
            entity.setTraceId(StrUtil.blankToDefault(request.traceId(), "N/A"));
            entity.setActorName(StrUtil.blankToDefault(request.actorName(), "anonymous"));
            entity.setAgentName(StrUtil.blankToDefault(request.agentName(), "cudx-agent"));
            entity.setRiskLevel((request.riskLevel() != null ? request.riskLevel() : AuditRiskLevel.LOW).name());
            entity.setStatus((request.status() != null ? request.status() : AuditStatus.SUCCESS).name());
            entity.setToolArgs(toolArgsJson);
            entity.setModelParams(modelParamsJson);
            entity.setToolResult(AuditSanitizer.truncate(request.toolResult(), 4000));
            entity.setErrorMessage(AuditSanitizer.truncate(request.errorMessage(), 1000));
            entity.setInputSummary(AuditSanitizer.truncate(request.inputSummary(), 2000));
            entity.setOutputSummary(AuditSanitizer.truncate(request.outputSummary(), 4000));
            entity.setInputTokens(ObjectUtil.defaultIfNull(request.inputTokens(), 0));
            entity.setOutputTokens(ObjectUtil.defaultIfNull(request.outputTokens(), 0));
            entity.setTotalTokens(ObjectUtil.defaultIfNull(request.totalTokens(), entity.getInputTokens() + entity.getOutputTokens()));
            entity.setEstimatedCost(ObjectUtil.defaultIfNull(request.estimatedCost(), BigDecimal.ZERO));
            entity.setLatencyMs(ObjectUtil.defaultIfNull(request.latencyMs(), 0L));
            entity.setBlocked(Boolean.TRUE.equals(request.blocked()));
            entity.setPrevHash(latestAgentTraceHash());
            entity.setRecordHash(computeAgentTraceHash(entity));
            entity.setArchived(false);
            entity.setCreatedAt(OffsetDateTime.now());
            agentTraceMapper.insert(entity);
        }

        // 实时异常告警检测
        evaluateRealtimeAlerts(entity);
        return entity.getId();
    }

    /**
     * 实时异常告警创建命令。
     */
    private record AlertCommand(
            String alertType,
            String severity,
            String title,
            String detail,
            String traceId,
            String sessionId,
            String actorName,
            OffsetDateTime dedupSince
    ) {}

    /**
     * 审计冷热分离归档作业上下文。
     */
    private record ArchiveJob(
            String auditType,
            OffsetDateTime cutoff,
            List<?> records,
            String triggeredBy,
            Runnable markArchived
    ) {}

    /**
     * 带水印合规导出上下文。
     */
    private record ExportContext(
            String prefix,
            String format,
            String exporter,
            List<?> rows,
            boolean isDataChange
    ) {}

    /**
     * 分页查询数据变更审计记录。
     *
     * @param query 查询条件
     * @return 数据变更审计分页结果
     */
    @Override
    public PageResult<DataChangeView> queryDataChanges(DataChangeQuery query) {
        DataChangeQuery q = query != null ? query : new DataChangeQuery();
        int safePage = Math.max(q.getPageNum(), 1);
        int safeSize = Math.min(Math.max(q.getPageSize(), 1), 200);
        LambdaQueryWrapper<AuditDataChangeEntity> wrapper = buildDataChangeQuery(q);
        Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<DataChangeView> records = page.getRecords().stream().map(this::toDataChangeView).toList();
        return PageResult.of(records, page.getTotal(), safePage, safeSize);
    }

    /**
     * 分页查询 Agent 审计轨迹记录。
     *
     * @param query 查询条件
     * @return Agent 审计轨迹分页结果
     */
    @Override
    public PageResult<AgentTraceView> queryAgentTraces(AgentTraceQuery query) {
        AgentTraceQuery q = query != null ? query : new AgentTraceQuery();
        int safePage = Math.max(q.getPageNum(), 1);
        int safeSize = Math.min(Math.max(q.getPageSize(), 1), 200);
        LambdaQueryWrapper<AuditAgentTraceEntity> wrapper = buildAgentTraceQuery(q);
        Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<AgentTraceView> records = page.getRecords().stream().map(this::toAgentTraceView).toList();
        return PageResult.of(records, page.getTotal(), safePage, safeSize);
    }

    /**
     * 按会话 ID 查询 Agent 全链路时间轴。
     *
     * @param sessionId 会话 ID
     * @return 按序列号升序排列的轨迹视图列表
     */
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

    /**
     * 汇总查询审计中心统计看板指标。
     *
     * @return 看板统计概览
     */
    @Override
    public DashboardStats getDashboardStats() {
        long totalDataChanges = dataChangeMapper.selectCount(null);
        OffsetDateTime todayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime();
        long todayDataChanges = dataChangeMapper.selectCount(
                new LambdaQueryWrapper<AuditDataChangeEntity>().ge(AuditDataChangeEntity::getCreatedAt, todayStart)
        );
        long totalAgentSteps = agentTraceMapper.selectCount(null);

        Long tokenSum = agentTraceMapper.sumTotalTokens();
        BigDecimal costSum = agentTraceMapper.sumEstimatedCost();

        long highRiskOrBlocked = agentTraceMapper.selectCount(
                new LambdaQueryWrapper<AuditAgentTraceEntity>()
                        .and(w -> w.eq(AuditAgentTraceEntity::getBlocked, true)
                                .or().in(AuditAgentTraceEntity::getRiskLevel,
                                        List.of(AuditRiskLevel.HIGH.name(), AuditRiskLevel.CRITICAL.name())))
        );
        long openAlerts = alertMapper.selectCount(
                new LambdaQueryWrapper<AuditAlertEntity>().eq(AuditAlertEntity::getStatus, AuditAlertStatus.OPEN.name())
        );

        Map<String, Long> stepDist = new LinkedHashMap<>();
        for (AuditAgentTraceMapper.CountBucket bucket : agentTraceMapper.countGroupByStepType()) {
            if (bucket.bucketKey() != null) {
                stepDist.put(bucket.bucketKey(), bucket.cnt() != null ? bucket.cnt() : 0L);
            }
        }

        Map<String, Long> riskDist = new LinkedHashMap<>();
        for (AuditAgentTraceMapper.CountBucket bucket : agentTraceMapper.countGroupByRiskLevel()) {
            if (bucket.bucketKey() != null) {
                riskDist.put(bucket.bucketKey(), bucket.cnt() != null ? bucket.cnt() : 0L);
            }
        }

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

    /**
     * 执行数据变更链与 Agent 轨迹链的防篡改哈希完整性校验。
     *
     * @return 双链校验汇总结果
     */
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

    /**
     * 分页查询实时异常告警列表。
     *
     * @param status    告警状态（可选）
     * @param alertType 告警类型（可选）
     * @param pageNum   页码，从 1 开始
     * @param pageSize  每页条数
     * @return 告警分页结果
     */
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

    /**
     * 处置指定异常告警并更新处理状态、处理人与备注信息。
     *
     * @param alertId   告警 ID
     * @param status    目标处理状态（ACKNOWLEDGED / RESOLVED / IGNORED）
     * @param comment   处理备注
     * @param handledBy 处理人用户名
     * @return 更新后的告警实体
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuditAlertEntity handleAlert(UUID alertId, String status, String comment, String handledBy) {
        AuditAlertEntity alert = alertMapper.selectById(alertId);
        if (alert == null) {
            throw BusinessException.notFound("告警记录不存在");
        }
        String normalized = defaultIfBlank(status, AuditAlertStatus.ACKNOWLEDGED.name()).toUpperCase(Locale.ROOT);
        if (!AuditAlertStatus.isValidHandleTarget(normalized)) {
            throw BusinessException.badRequest("无效的告警处理状态：" + status);
        }
        alert.setStatus(normalized);
        alert.setHandledBy(defaultIfBlank(handledBy, BuiltInRoleConstants.USERNAME_ADMIN));
        alert.setHandledComment(comment);
        alert.setHandledAt(OffsetDateTime.now());
        alertMapper.updateById(alert);
        return alert;
    }

    /**
     * 查询所有冷热分离归档历史记录。
     *
     * @return 按创建时间倒序排列的归档日志列表
     */
    @Override
    public List<AuditArchiveLogEntity> listArchiveLogs() {
        return archiveLogMapper.selectList(
                new LambdaQueryWrapper<AuditArchiveLogEntity>().orderByDesc(AuditArchiveLogEntity::getCreatedAt)
        );
    }

    /**
     * 执行冷热分离归档，分别归档超过热数据保留期的数据变更记录与 Agent 轨迹记录。
     *
     * @param retentionDays 热数据保留天数（为空或非正数时使用默认配置）
     * @param triggeredBy   触发人或调度任务标识
     * @return 本次生成的归档日志列表
     */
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

    /**
     * 带水印合规导出数据变更审计记录（单次最多导出 5000 条）。
     *
     * @param query    查询与导出格式参数
     * @param exporter 导出操作人
     * @return 导出文件载荷
     */
    @Override
    public ExportPayload exportDataChanges(DataChangeQuery query, String exporter) {
        DataChangeQuery q = query != null ? query : new DataChangeQuery();
        LambdaQueryWrapper<AuditDataChangeEntity> wrapper = buildDataChangeQuery(q);
        Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(new Page<>(1, 5000), wrapper);
        List<DataChangeView> rows = page.getRecords().stream().map(this::toDataChangeView).toList();
        return buildWatermarkedExport(new ExportContext("data-changes", q.getFormat(), exporter, rows, true));
    }

    /**
     * 带水印合规导出 Agent 审计轨迹记录（单次最多导出 5000 条）。
     *
     * @param query    查询与导出格式参数
     * @param exporter 导出操作人
     * @return 导出文件载荷
     */
    @Override
    public ExportPayload exportAgentTraces(AgentTraceQuery query, String exporter) {
        AgentTraceQuery q = query != null ? query : new AgentTraceQuery();
        LambdaQueryWrapper<AuditAgentTraceEntity> wrapper = buildAgentTraceQuery(q);
        Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(new Page<>(1, 5000), wrapper);
        List<AgentTraceView> rows = page.getRecords().stream().map(this::toAgentTraceView).toList();
        return buildWatermarkedExport(new ExportContext("agent-traces", q.getFormat(), exporter, rows, false));
    }

    // ==================== 内部辅助方法 ====================

    /**
     * 基于新写入的 Agent 审计事件执行实时异常告警规则评估（工具高频失败、Token 飙升、护栏拦截及极高危意图）。
     *
     * @param event 新写入的 Agent 审计轨迹实体
     */
    private void evaluateRealtimeAlerts(AuditAgentTraceEntity event) {
        try {
            // 1. 高频工具调用失败告警
            if ((AgentAuditEventType.TOOL_CALL.matches(event.getStepType())
                    || AgentAuditEventType.MCP_CALL.matches(event.getStepType()))
                    && !AuditStatus.SUCCESS.name().equalsIgnoreCase(event.getStatus())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(toolFailureWindowMinutes);
                long failCount = agentTraceMapper.selectCount(
                        new LambdaQueryWrapper<AuditAgentTraceEntity>()
                                .in(AuditAgentTraceEntity::getStepType,
                                        List.of(AgentAuditEventType.TOOL_CALL.name(), AgentAuditEventType.MCP_CALL.name()))
                                .ne(AuditAgentTraceEntity::getStatus, AuditStatus.SUCCESS.name())
                                .ge(AuditAgentTraceEntity::getCreatedAt, windowStart)
                );
                if (failCount >= toolFailureThreshold) {
                    createAlertIfAbsent(new AlertCommand("TOOL_FAILURE_SPIKE", AuditRiskLevel.HIGH.name(),
                            "高频工具调用失败告警",
                            String.format("近 %d 分钟内工具/MCP 调用累计失败 %d 次（最新工具：%s，错误：%s）",
                                    toolFailureWindowMinutes, failCount, event.getToolName(), event.getErrorMessage()),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart));
                }
            }

            // 2. 单次会话 Token 异常飙升告警
            if (hasText(event.getSessionId()) && event.getTotalTokens() != null && event.getTotalTokens() > 0) {
                Long sessionTokens = agentTraceMapper.sumSessionTokens(event.getSessionId());
                if (sessionTokens != null && sessionTokens >= sessionTokenSpikeThreshold) {
                    OffsetDateTime recent = OffsetDateTime.now().minusHours(1);
                    createAlertIfAbsent(new AlertCommand("TOKEN_SPIKE", AuditRiskLevel.MEDIUM.name(),
                            "单次会话 Token 消耗异常飙升",
                            String.format("会话 %s 累计 Token 消耗已达 %d（超过告警阈值 %d）",
                                    event.getSessionId(), sessionTokens, sessionTokenSpikeThreshold),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), recent));
                }
            }

            // 3. 安全护栏 / 连续越权拦截告警
            if (Boolean.TRUE.equals(event.getBlocked()) || AgentAuditEventType.GUARDRAIL.matches(event.getStepType())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(guardrailWindowMinutes);
                long blockedCount = agentTraceMapper.selectCount(
                        new LambdaQueryWrapper<AuditAgentTraceEntity>()
                                .eq(AuditAgentTraceEntity::getBlocked, true)
                                .eq(hasText(event.getActorName()), AuditAgentTraceEntity::getActorName, event.getActorName())
                                .ge(AuditAgentTraceEntity::getCreatedAt, windowStart)
                );
                if (blockedCount >= guardrailThreshold
                        || AuditRiskLevel.CRITICAL.name().equalsIgnoreCase(event.getRiskLevel())) {
                    createAlertIfAbsent(new AlertCommand("GUARDRAIL_VIOLATION", AuditRiskLevel.CRITICAL.name(),
                            "安全护栏 / 越权访问拦截告警",
                            String.format("操作人 %s 近 %d 分钟内触发安全拦截 %d 次（类型：%s，详情：%s）",
                                    event.getActorName(), guardrailWindowMinutes, blockedCount,
                                    event.getGuardrailType(), event.getGuardrailDetail()),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart));
                }
            }

            // 4. 极高危操作意图或高危工具调用告警（Prompt 极高危意图 / ToolCall 破坏性调用）
            if ((AgentAuditEventType.USER_INPUT.matches(event.getStepType())
                    || AgentAuditEventType.TOOL_CALL.matches(event.getStepType())
                    || AgentAuditEventType.MCP_CALL.matches(event.getStepType()))
                    && AuditRiskLevel.CRITICAL.name().equalsIgnoreCase(event.getRiskLevel())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(guardrailWindowMinutes);
                boolean isTool = !AgentAuditEventType.USER_INPUT.matches(event.getStepType());
                createAlertIfAbsent(new AlertCommand("HIGH_RISK_INTENT", AuditRiskLevel.CRITICAL.name(),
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
                        event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart));
            }
        } catch (Exception ex) {
            log.warn("Realtime alert evaluation failed: {}", ex.getMessage());
        }
    }

    /**
     * 在去重时间窗口内不存在同类未关闭告警时创建新的实时异常告警。
     *
     * @param cmd 告警创建命令
     */
    private void createAlertIfAbsent(AlertCommand cmd) {
        long existing = alertMapper.selectCount(
                new LambdaQueryWrapper<AuditAlertEntity>()
                        .eq(AuditAlertEntity::getAlertType, cmd.alertType())
                        .eq(AuditAlertEntity::getStatus, AuditAlertStatus.OPEN.name())
                        .eq(hasText(cmd.sessionId()), AuditAlertEntity::getSessionId, cmd.sessionId())
                        .ge(AuditAlertEntity::getCreatedAt, cmd.dedupSince())
        );
        if (existing > 0) {
            return;
        }
        AuditAlertEntity alert = new AuditAlertEntity();
        CudxBeanUtil.copyProperties(cmd, alert);
        alert.setId(UuidV7Util.nextId());
        alert.setTenantId(TenantConstants.DEFAULT_TENANT);
        alert.setStatus(AuditAlertStatus.OPEN.name());
        alert.setCreatedAt(OffsetDateTime.now());
        alertMapper.insert(alert);
    }

    /**
     * 按序列号逐条校验数据变更审计表的哈希链完整性。
     *
     * @return 数据变更链校验报告
     */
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

    /**
     * 按序列号逐条校验 Agent 审计轨迹表的哈希链完整性。
     *
     * @return Agent 轨迹链校验报告
     */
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

    /**
     * 获取数据变更审计表最新一条记录的哈希值；无记录时返回创世哈希。
     *
     * @return 最新记录哈希或创世哈希
     */
    private String latestDataChangeHash() {
        Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<AuditDataChangeEntity>().orderByDesc(AuditDataChangeEntity::getSeqNo)
        );
        return page.getRecords().isEmpty() ? AuditHashUtil.GENESIS_HASH : page.getRecords().get(0).getRecordHash();
    }

    /**
     * 获取 Agent 审计轨迹表最新一条记录的哈希值；无记录时返回创世哈希。
     *
     * @return 最新记录哈希或创世哈希
     */
    private String latestAgentTraceHash() {
        Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<AuditAgentTraceEntity>().orderByDesc(AuditAgentTraceEntity::getSeqNo)
        );
        return page.getRecords().isEmpty() ? AuditHashUtil.GENESIS_HASH : page.getRecords().get(0).getRecordHash();
    }

    /**
     * 计算数据变更审计记录的链式 SHA-256 哈希。
     *
     * @param e 数据变更审计实体
     * @return 计算得到的记录哈希
     */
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

    /**
     * 计算 Agent 审计轨迹记录的链式 SHA-256 哈希。
     *
     * @param e Agent 审计轨迹实体
     * @return 计算得到的记录哈希
     */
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

    /**
     * 归档指定截止时间之前的未归档数据变更审计记录。
     *
     * @param cutoff      归档截止时间
     * @param triggeredBy 触发人标识
     * @return 归档日志实体
     */
    private AuditArchiveLogEntity archiveDataChangesBefore(OffsetDateTime cutoff, String triggeredBy) {
        List<AuditDataChangeEntity> candidates = dataChangeMapper.selectList(
                new LambdaQueryWrapper<AuditDataChangeEntity>()
                        .eq(AuditDataChangeEntity::getArchived, false)
                        .lt(AuditDataChangeEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditDataChangeEntity::getSeqNo)
        );
        return writeArchiveFile(new ArchiveJob("DATA_CHANGE", cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditDataChangeEntity::getId).toList();
                dataChangeMapper.update(null, new LambdaUpdateWrapper<AuditDataChangeEntity>()
                        .in(AuditDataChangeEntity::getId, ids)
                        .set(AuditDataChangeEntity::getArchived, true));
            }
        }));
    }

    /**
     * 归档指定截止时间之前的未归档 Agent 审计轨迹记录。
     *
     * @param cutoff      归档截止时间
     * @param triggeredBy 触发人标识
     * @return 归档日志实体
     */
    private AuditArchiveLogEntity archiveAgentTracesBefore(OffsetDateTime cutoff, String triggeredBy) {
        List<AuditAgentTraceEntity> candidates = agentTraceMapper.selectList(
                new LambdaQueryWrapper<AuditAgentTraceEntity>()
                        .eq(AuditAgentTraceEntity::getArchived, false)
                        .lt(AuditAgentTraceEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditAgentTraceEntity::getSeqNo)
        );
        return writeArchiveFile(new ArchiveJob("AGENT_TRACE", cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditAgentTraceEntity::getId).toList();
                agentTraceMapper.update(null, new LambdaUpdateWrapper<AuditAgentTraceEntity>()
                        .in(AuditAgentTraceEntity::getId, ids)
                        .set(AuditAgentTraceEntity::getArchived, true));
            }
        }));
    }

    /**
     * 将待归档记录序列化为 JSONL 文件写入本地归档目录，计算文件摘要并记录归档日志。
     *
     * @param job 归档作业上下文
     * @return 归档日志实体
     */
    private AuditArchiveLogEntity writeArchiveFile(ArchiveJob job) {
        String auditType = job.auditType();
        List<?> records = job.records();
        AuditArchiveLogEntity logEntity = new AuditArchiveLogEntity();
        logEntity.setId(UuidV7Util.nextId());
        logEntity.setAuditType(auditType);
        logEntity.setCutoffTime(job.cutoff());
        logEntity.setRecordCount((long) records.size());
        logEntity.setTriggeredBy(job.triggeredBy());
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
            job.markArchived().run();

            logEntity.setArchivePath(target.toString());
            logEntity.setFileSha256(sha256);
            logEntity.setStatus(AuditStatus.SUCCESS.name());
        } catch (Exception ex) {
            log.error("Archive {} failed: {}", auditType, ex.getMessage(), ex);
            logEntity.setStatus(AuditStatus.FAILED.name());
            logEntity.setArchivePath(ex.getMessage());
        }
        archiveLogMapper.insert(logEntity);
        return logEntity;
    }

    /**
     * 根据导出格式构造带合规水印与 SHA-256 校验和的导出文件（支持 JSON 与带 BOM 的 CSV）。
     *
     * @param ctx 导出上下文
     * @return 导出文件载荷
     */
    private ExportPayload buildWatermarkedExport(ExportContext ctx) {
        String prefix = ctx.prefix();
        String format = ctx.format();
        String exporter = ctx.exporter();
        List<?> rows = ctx.rows();
        boolean isDataChange = ctx.isDataChange();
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

    /**
     * 将字段值转义为符合 RFC 4180 规范的 CSV 单元格字符串。
     *
     * @param val 原始单元格值
     * @return 转义后的 CSV 字符串
     */
    private String csvCell(Object val) {
        if (val == null) return "";
        String s = String.valueOf(val).replace("\"", "\"\"");
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s + "\"";
        }
        return s;
    }

    /**
     * 构建数据变更审计查询条件包装器。
     *
     * @param q 数据变更查询参数
     * @return MyBatis-Plus 查询条件包装器
     */
    private LambdaQueryWrapper<AuditDataChangeEntity> buildDataChangeQuery(DataChangeQuery q) {
        return new LambdaQueryWrapper<AuditDataChangeEntity>()
                .eq(hasText(q.getBizModule()), AuditDataChangeEntity::getBizModule, q.getBizModule())
                .like(hasText(q.getBizTable()), AuditDataChangeEntity::getBizTable, q.getBizTable())
                .like(hasText(q.getBizId()), AuditDataChangeEntity::getBizId, q.getBizId())
                .eq(hasText(q.getAction()), AuditDataChangeEntity::getAction, q.getAction())
                .eq(hasText(q.getActorType()), AuditDataChangeEntity::getActorType, q.getActorType())
                .like(hasText(q.getActorName()), AuditDataChangeEntity::getActorName, q.getActorName())
                .eq(hasText(q.getTraceId()), AuditDataChangeEntity::getTraceId, q.getTraceId())
                .ge(q.getStartTime() != null, AuditDataChangeEntity::getCreatedAt, q.getStartTime())
                .le(q.getEndTime() != null, AuditDataChangeEntity::getCreatedAt, q.getEndTime())
                .orderByDesc(AuditDataChangeEntity::getSeqNo);
    }

    /**
     * 构建 Agent 审计轨迹查询条件包装器。
     *
     * @param q Agent 审计轨迹查询参数
     * @return MyBatis-Plus 查询条件包装器
     */
    private LambdaQueryWrapper<AuditAgentTraceEntity> buildAgentTraceQuery(AgentTraceQuery q) {
        return new LambdaQueryWrapper<AuditAgentTraceEntity>()
                .eq(hasText(q.getSessionId()), AuditAgentTraceEntity::getSessionId, q.getSessionId())
                .eq(hasText(q.getTraceId()), AuditAgentTraceEntity::getTraceId, q.getTraceId())
                .eq(hasText(q.getStepType()), AuditAgentTraceEntity::getStepType, q.getStepType())
                .eq(hasText(q.getRiskLevel()), AuditAgentTraceEntity::getRiskLevel, q.getRiskLevel())
                .like(hasText(q.getModelName()), AuditAgentTraceEntity::getModelName, q.getModelName())
                .like(hasText(q.getActorName()), AuditAgentTraceEntity::getActorName, q.getActorName())
                .eq(q.getBlocked() != null, AuditAgentTraceEntity::getBlocked, q.getBlocked())
                .ge(q.getStartTime() != null, AuditAgentTraceEntity::getCreatedAt, q.getStartTime())
                .le(q.getEndTime() != null, AuditAgentTraceEntity::getCreatedAt, q.getEndTime())
                .orderByDesc(AuditAgentTraceEntity::getSeqNo);
    }

    /**
     * 将数据变更审计实体转换为前端展示视图对象。
     *
     * @param e 数据变更审计实体
     * @return 数据变更审计视图对象
     */
    private DataChangeView toDataChangeView(AuditDataChangeEntity e) {
        return new DataChangeView(
                e.getId(), e.getSeqNo(), e.getTenantId(), e.getBizModule(), e.getBizTable(), e.getBizId(),
                e.getAction(), e.getActorType(), e.getActorId(), e.getActorName(), e.getActorRole(),
                e.getTraceId(), e.getSessionId(), e.getClientIp(), e.getRequestUri(),
                fromJsonMap(e.getBeforeData()), fromJsonMap(e.getAfterData()), fromJsonDiffs(e.getChangedFields()),
                e.getExecutedSql(), e.getAffectedRows(),
                e.getReason(), e.getTicketNo(), e.getPrevHash(), e.getRecordHash(), e.getArchived(), e.getCreatedAt()
        );
    }

    /**
     * 将 Agent 审计轨迹实体转换为前端展示视图对象。
     *
     * @param e Agent 审计轨迹实体
     * @return Agent 审计轨迹视图对象
     */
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

    /**
     * 将对象序列化为紧凑 JSON 字符串，异常时返回 {@code null}。
     *
     * @param value 待序列化对象
     * @return JSON 字符串或 {@code null}
     */
    private String toJson(Object value) {
        if (value == null) return null;
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize audit object to JSON: {}", ex.getMessage(), ex);
            return null;
        }
    }

    /**
     * 将对象序列化为格式化缩进的 JSON 字符串，异常时返回空对象 {@code "{}"}。
     *
     * @param value 待序列化对象
     * @return 格式化 JSON 字符串
     */
    private String toPrettyJson(Object value) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize audit object to pretty JSON: {}", ex.getMessage(), ex);
            return "{}";
        }
    }

    /**
     * 将 JSON 字符串反序列化为键值对 Map，空串或解析失败时返回 {@code null}。
     *
     * @param json JSON 字符串
     * @return 反序列化后的 Map 或 {@code null}
     */
    private Map<String, Object> fromJsonMap(String json) {
        if (!hasText(json)) return null;
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            log.warn("Failed to deserialize audit JSON to map: {}", ex.getMessage(), ex);
            return null;
        }
    }

    /**
     * 将字段变更差异 JSON 反序列化为差异列表，空串或解析失败时返回空列表。
     *
     * @param json 字段差异 JSON 字符串
     * @return 字段变更差异列表
     */
    private List<AuditDiffUtil.FieldDiff> fromJsonDiffs(String json) {
        if (!hasText(json)) return List.of();
        try {
            return objectMapper.readValue(json, DIFF_LIST_TYPE);
        } catch (Exception ex) {
            log.warn("Failed to deserialize audit JSON diffs: {}", ex.getMessage(), ex);
            return List.of();
        }
    }

    /**
     * 判断字符串是否非空且包含非空白字符。
     *
     * @param val 待检测字符串
     * @return 包含有效文本返回 {@code true}，否则返回 {@code false}
     */
    private static boolean hasText(String val) {
        return val != null && !val.isBlank();
    }

    /**
     * 字符串为空白时返回默认值，否则返回去除首尾空白后的原值。
     *
     * @param val      原始字符串
     * @param fallback 默认兜底值
     * @return 处理后的字符串
     */
    private static String defaultIfBlank(String val, String fallback) {
        return hasText(val) ? val.trim() : fallback;
    }
}
