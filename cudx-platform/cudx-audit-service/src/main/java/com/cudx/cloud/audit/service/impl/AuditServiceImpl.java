package com.cudx.cloud.audit.service.impl;

import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.dto.DataChangeAuditRequest;
import com.cudx.cloud.audit.dto.AgentTraceQuery;
import com.cudx.cloud.audit.dto.DataChangeQuery;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.enums.AuditAlertStatus;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditActorType;
import com.cudx.cloud.common.audit.AuditDiffUtil;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 审计中心核心业务实现类。
 * <p>
 * 负责数据变更与 Agent 全链路轨迹的 Append-Only 写入、分页查询、会话时间轴与统计看板，
 * 并将防篡改哈希链校验、实时异常告警评估及冷热归档水印导出委托给对应专业协作者。
 */
@Slf4j
@Service
public class AuditServiceImpl implements AuditService {

    private static final int MAX_QUERY_PAGE_SIZE = 200;
    private static final int MAX_EXPORT_ROWS = 5000;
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
    private final ObjectMapper objectMapper;
    private final AuditHashChainSupport hashChainSupport;
    private final AuditAlertSupport alertSupport;
    private final AuditArchiveExportSupport archiveExportSupport;

    private final Object dataChangeChainLock = new Object();
    private final Object agentTraceChainLock = new Object();

    /**
     * 构造审计业务实现类。
     *
     * @param dataChangeMapper     数据变更审计 Mapper
     * @param agentTraceMapper     Agent 审计轨迹 Mapper
     * @param alertMapper          实时异常告警 Mapper
     * @param objectMapper         JSON 序列化器
     * @param hashChainSupport     防篡改哈希链协作者
     * @param alertSupport         实时异常告警协作者
     * @param archiveExportSupport 冷热归档与水印导出协作者
     */
    public AuditServiceImpl(
            AuditDataChangeMapper dataChangeMapper,
            AuditAgentTraceMapper agentTraceMapper,
            AuditAlertMapper alertMapper,
            ObjectMapper objectMapper,
            AuditHashChainSupport hashChainSupport,
            AuditAlertSupport alertSupport,
            AuditArchiveExportSupport archiveExportSupport
    ) {
        this.dataChangeMapper = dataChangeMapper;
        this.agentTraceMapper = agentTraceMapper;
        this.alertMapper = alertMapper;
        this.objectMapper = objectMapper;
        this.hashChainSupport = hashChainSupport;
        this.alertSupport = alertSupport;
        this.archiveExportSupport = archiveExportSupport;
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
            entity.setPrevHash(hashChainSupport.latestDataChangeHash());
            entity.setRecordHash(hashChainSupport.computeDataChangeHash(entity));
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
            entity.setPrevHash(hashChainSupport.latestAgentTraceHash());
            entity.setRecordHash(hashChainSupport.computeAgentTraceHash(entity));
            entity.setArchived(false);
            entity.setCreatedAt(OffsetDateTime.now());
            agentTraceMapper.insert(entity);
        }

        alertSupport.evaluateRealtimeAlerts(entity);
        return entity.getId();
    }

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
        int safeSize = Math.min(Math.max(q.getPageSize(), 1), MAX_QUERY_PAGE_SIZE);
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
        int safeSize = Math.min(Math.max(q.getPageSize(), 1), MAX_QUERY_PAGE_SIZE);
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
                archiveExportSupport.getHotRetentionDays(),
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
        return hashChainSupport.verifyIntegrity();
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
        return alertSupport.queryAlerts(status, alertType, pageNum, pageSize);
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
        return alertSupport.handleAlert(alertId, status, comment, handledBy);
    }

    /**
     * 查询所有冷热分离归档历史记录。
     *
     * @return 按创建时间倒序排列的归档日志列表
     */
    @Override
    public List<AuditArchiveLogEntity> listArchiveLogs() {
        return archiveExportSupport.listArchiveLogs();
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
        return archiveExportSupport.runArchive(retentionDays, triggeredBy);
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
        Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(new Page<>(1, MAX_EXPORT_ROWS), wrapper);
        List<DataChangeView> rows = page.getRecords().stream().map(this::toDataChangeView).toList();
        return archiveExportSupport.buildWatermarkedExport(
                new AuditArchiveExportSupport.ExportContext("data-changes", q.getFormat(), exporter, rows, true)
        );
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
        Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(new Page<>(1, MAX_EXPORT_ROWS), wrapper);
        List<AgentTraceView> rows = page.getRecords().stream().map(this::toAgentTraceView).toList();
        return archiveExportSupport.buildWatermarkedExport(
                new AuditArchiveExportSupport.ExportContext("agent-traces", q.getFormat(), exporter, rows, false)
        );
    }

    /**
     * 构建数据变更审计查询条件包装器。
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

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize audit object to JSON: {}", ex.getMessage(), ex);
            return null;
        }
    }

    private Map<String, Object> fromJsonMap(String json) {
        if (!hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            log.warn("Failed to deserialize audit JSON to map: {}", ex.getMessage(), ex);
            return null;
        }
    }

    private List<AuditDiffUtil.FieldDiff> fromJsonDiffs(String json) {
        if (!hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, DIFF_LIST_TYPE);
        } catch (Exception ex) {
            log.warn("Failed to deserialize audit JSON diffs: {}", ex.getMessage(), ex);
            return List.of();
        }
    }

    private static boolean hasText(String val) {
        return val != null && !val.isBlank();
    }
}
