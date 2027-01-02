package com.cudx.cloud.audit.service.impl;

import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.dto.DataChangeAuditRequest;
import com.cudx.cloud.api.audit.dto.LoginAuditEventRequest;
import com.cudx.cloud.api.audit.enums.LoginAuditEventType;
import com.cudx.cloud.api.audit.enums.LoginAuditMethod;
import com.cudx.cloud.audit.dto.AgentTraceQuery;
import com.cudx.cloud.audit.dto.DataChangeQuery;
import com.cudx.cloud.audit.dto.LoginLogQuery;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.entity.AuditLoginLogEntity;
import com.cudx.cloud.audit.enums.AuditAlertStatus;
import com.cudx.cloud.audit.enums.AuditCategory;
import com.cudx.cloud.audit.enums.AuditErrorCode;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.mapper.AuditLoginLogMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.audit.util.UserAgentParser;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditActorType;
import com.cudx.cloud.common.audit.AuditDiffUtil;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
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
import java.util.Objects;
import java.util.Set;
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
    private static final long DATA_CHANGE_CHAIN_LOCK_KEY = 71001001L;
    private static final long AGENT_TRACE_CHAIN_LOCK_KEY = 71001002L;
    private static final CopyOptions DATA_CHANGE_COPY_OPTIONS = CopyOptions.create()
            .setIgnoreNullValue(true)
            .setIgnoreProperties("action", "actorType", "beforeData", "afterData");
    private static final CopyOptions AGENT_TRACE_COPY_OPTIONS = CopyOptions.create()
            .setIgnoreNullValue(true)
            .setIgnoreProperties("riskLevel", "status", "toolArgs", "modelParams");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final AuditDataChangeMapper dataChangeMapper;
    private final AuditAgentTraceMapper agentTraceMapper;
    private final AuditLoginLogMapper loginLogMapper;
    private final AuditAlertMapper alertMapper;
    private final ObjectMapper objectMapper;
    private final AuditHashChainSupport hashChainSupport;
    private final AuditAlertSupport alertSupport;
    private final AuditArchiveExportSupport archiveExportSupport;

    /**
     * 构造审计业务实现类。
     *
     * @param dataChangeMapper     数据变更审计 Mapper
     * @param agentTraceMapper     Agent 审计轨迹 Mapper
     * @param loginLogMapper       登录审计日志 Mapper
     * @param alertMapper          实时异常告警 Mapper
     * @param objectMapper         JSON 序列化器
     * @param hashChainSupport     防篡改哈希链协作者
     * @param alertSupport         实时异常告警协作者
     * @param archiveExportSupport 冷热归档与水印导出协作者
     */
    @SuppressWarnings("java:S107")
    public AuditServiceImpl(
            AuditDataChangeMapper dataChangeMapper,
            AuditAgentTraceMapper agentTraceMapper,
            AuditLoginLogMapper loginLogMapper,
            AuditAlertMapper alertMapper,
            ObjectMapper objectMapper,
            AuditHashChainSupport hashChainSupport,
            AuditAlertSupport alertSupport,
            AuditArchiveExportSupport archiveExportSupport
    ) {
        this.dataChangeMapper = dataChangeMapper;
        this.agentTraceMapper = agentTraceMapper;
        this.loginLogMapper = loginLogMapper;
        this.alertMapper = alertMapper;
        this.objectMapper = objectMapper;
        this.hashChainSupport = hashChainSupport;
        this.alertSupport = alertSupport;
        this.archiveExportSupport = archiveExportSupport;
    }

    /**
     * 追加写入数据变更审计记录，自动执行敏感字段脱敏及哈希链计算（字段级 Diff 在查询时按需实时计算）。
     *
     * @param request 数据变更审计上报请求
     * @return 新建审计记录 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public UUID recordDataChange(DataChangeAuditRequest request) {
        if (request == null || !hasText(request.bizModule()) || !hasText(request.bizTable()) || request.action() == null) {
            // 数据变更审计缺少必填字段（bizModule / bizTable / action）
            throw BusinessException.of(AuditErrorCode.DATA_CHANGE_REQUIRED_FIELDS);
        }

        Map<String, Object> beforeMap = AuditSanitizer.sanitizeMap(request.beforeData());
        Map<String, Object> afterMap = AuditSanitizer.sanitizeMap(request.afterData());

        String beforeJson = toJson(beforeMap);
        String afterJson = toJson(afterMap);

        // 事务级咨询锁串行化同链追加，确保 prevHash 读取与 recordHash 写入形成严格单调连续的防篡改哈希链
        dataChangeMapper.acquireChainLock(DATA_CHANGE_CHAIN_LOCK_KEY);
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
        entity.setExecutedSql(AuditSanitizer.truncate(request.executedSql(), 8000));
        entity.setAffectedRows(request.affectedRows());
        entity.setPrevHash(hashChainSupport.latestDataChangeHash());
        entity.setRecordHash(hashChainSupport.computeDataChangeHash(entity));
        entity.setArchived(false);
        dataChangeMapper.insert(entity);
        return id;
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
            // Agent 审计事件缺少必填字段（stepType）
            throw BusinessException.of(AuditErrorCode.AGENT_EVENT_REQUIRED_FIELDS);
        }

        String toolArgsJson = toJson(AuditSanitizer.sanitizeMap(request.toolArgs()));
        String modelParamsJson = toJson(AuditSanitizer.sanitizeMap(request.modelParams()));

        // 事务级咨询锁串行化 Agent 轨迹链写入，避免并发插入导致哈希链分叉
        agentTraceMapper.acquireChainLock(AGENT_TRACE_CHAIN_LOCK_KEY);
        AuditAgentTraceEntity entity = new AuditAgentTraceEntity();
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
        agentTraceMapper.insert(entity);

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
     * 按会话 ID 查询 Agent 全链路时间轴（强制绑定当前用户租户与数据权限范围）。
     *
     * @param sessionId 会话 ID
     * @return 按序列号升序排列的轨迹视图列表
     */
    @Override
    public List<AgentTraceView> getSessionTimeline(String sessionId) {
        if (!hasText(sessionId)) {
            // sessionId 不能为空
            throw BusinessException.of(AuditErrorCode.SESSION_ID_REQUIRED);
        }
        UserContext user = UserContextHolder.requireUser();
        String tenantId = resolveTenantId(user);
        LambdaQueryWrapper<AuditAgentTraceEntity> wrapper = new LambdaQueryWrapper<AuditAgentTraceEntity>()
                .eq(AuditAgentTraceEntity::getTenantId, tenantId)
                .eq(AuditAgentTraceEntity::getSessionId, sessionId.trim())
                .orderByAsc(AuditAgentTraceEntity::getSeqNo);
        applyAgentTraceDataScope(wrapper, user);
        List<AuditAgentTraceEntity> list = agentTraceMapper.selectList(wrapper);
        return list.stream().map(this::toAgentTraceView).toList();
    }

    /**
     * 汇总查询当前租户的审计中心统计看板指标。
     *
     * @return 看板统计概览
     */
    @Override
    public DashboardStats getDashboardStats() {
        UserContext user = UserContextHolder.requireUser();
        String tenantId = resolveTenantId(user);
        long totalDataChanges = dataChangeMapper.selectCount(
                new LambdaQueryWrapper<AuditDataChangeEntity>().eq(AuditDataChangeEntity::getTenantId, tenantId)
        );
        OffsetDateTime todayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime();
        long todayDataChanges = dataChangeMapper.selectCount(
                new LambdaQueryWrapper<AuditDataChangeEntity>()
                        .eq(AuditDataChangeEntity::getTenantId, tenantId)
                        .ge(AuditDataChangeEntity::getCreatedAt, todayStart)
        );
        long totalAgentSteps = agentTraceMapper.selectCount(
                new LambdaQueryWrapper<AuditAgentTraceEntity>().eq(AuditAgentTraceEntity::getTenantId, tenantId)
        );

        Long tokenSum = agentTraceMapper.sumTotalTokens(tenantId);
        BigDecimal costSum = agentTraceMapper.sumEstimatedCost(tenantId);

        long highRiskOrBlocked = agentTraceMapper.selectCount(
                new LambdaQueryWrapper<AuditAgentTraceEntity>()
                        .eq(AuditAgentTraceEntity::getTenantId, tenantId)
                        .and(w -> w.eq(AuditAgentTraceEntity::getBlocked, true)
                                .or().in(AuditAgentTraceEntity::getRiskLevel,
                                        List.of(AuditRiskLevel.HIGH.name(), AuditRiskLevel.CRITICAL.name())))
        );
        long openAlerts = alertMapper.selectCount(
                new LambdaQueryWrapper<AuditAlertEntity>()
                        .eq(AuditAlertEntity::getTenantId, tenantId)
                        .eq(AuditAlertEntity::getStatus, AuditAlertStatus.OPEN.name())
        );

        long totalLoginLogs = loginLogMapper.selectCount(
                new LambdaQueryWrapper<AuditLoginLogEntity>()
                        .eq(AuditLoginLogEntity::getTenantId, tenantId)
        );
        long todayLoginLogs = loginLogMapper.selectCount(
                new LambdaQueryWrapper<AuditLoginLogEntity>()
                        .eq(AuditLoginLogEntity::getTenantId, tenantId)
                        .ge(AuditLoginLogEntity::getCreatedAt, todayStart)
        );
        long todayFailedLogins = loginLogMapper.selectCount(
                new LambdaQueryWrapper<AuditLoginLogEntity>()
                        .eq(AuditLoginLogEntity::getTenantId, tenantId)
                        .eq(AuditLoginLogEntity::getStatus, AuditStatus.FAILED.name())
                        .ge(AuditLoginLogEntity::getCreatedAt, todayStart)
        );

        Map<String, Long> stepDist = new LinkedHashMap<>();
        for (AuditAgentTraceMapper.CountBucket bucket : agentTraceMapper.countGroupByStepType(tenantId)) {
            if (bucket.bucketKey() != null) {
                stepDist.put(bucket.bucketKey(), bucket.cnt() != null ? bucket.cnt() : 0L);
            }
        }

        Map<String, Long> riskDist = new LinkedHashMap<>();
        for (AuditAgentTraceMapper.CountBucket bucket : agentTraceMapper.countGroupByRiskLevel(tenantId)) {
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
                totalLoginLogs,
                todayLoginLogs,
                todayFailedLogins,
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
     * 获取最近一次防篡改哈希链完整性校验结果。
     *
     * @return 最近一次完整性校验结果，无记录时返回 {@code null}
     */
    @Override
    public IntegrityVerifyResult getLatestIntegrityResult() {
        return hashChainSupport.getLatestVerifyResult();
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
     * 受控下载指定批次的冷归档文件。
     *
     * @param archiveId 归档批次记录 ID
     * @return 归档文件载荷
     */
    @Override
    public ExportPayload downloadArchive(UUID archiveId) {
        return archiveExportSupport.downloadArchive(archiveId);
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
                new AuditArchiveExportSupport.ExportContext(
                        "data-changes", q.getFormat(), exporter, rows, AuditCategory.DATA_CHANGE)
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
                new AuditArchiveExportSupport.ExportContext(
                        "agent-traces", q.getFormat(), exporter, rows, AuditCategory.AGENT_TRACE)
        );
    }

    /**
     * 追加写入登录审计日志，自动解析客户端浏览器与操作系统，并在认证失败时触发防暴力破解实时告警评估。
     *
     * @param request 登录审计事件上报请求
     * @return 新建登录审计记录 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public UUID recordLoginEvent(LoginAuditEventRequest request) {
        if (request == null) {
            // 登录审计事件请求不能为空
            throw BusinessException.of(AuditErrorCode.LOGIN_EVENT_REQUIRED);
        }
        UserAgentParser.ClientInfo clientInfo = UserAgentParser.parse(request.userAgent());
        AuditLoginLogEntity entity = new AuditLoginLogEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(StrUtil.blankToDefault(request.tenantId(), TenantConstants.DEFAULT_TENANT));
        entity.setOrgId(request.orgId());
        entity.setUserId(request.userId());
        entity.setUsername(StrUtil.blankToDefault(request.username(), "unknown"));
        entity.setEventType((request.eventType() != null ? request.eventType() : LoginAuditEventType.LOGIN).name());
        entity.setLoginMethod((request.loginMethod() != null ? request.loginMethod() : LoginAuditMethod.PASSWORD).name());
        entity.setClientId(AuditSanitizer.truncate(request.clientId(), 64));
        entity.setStatus((request.status() != null ? request.status() : AuditStatus.SUCCESS).name());
        entity.setFailureReason(AuditSanitizer.truncate(request.failureReason(), 512));
        entity.setClientIp(AuditSanitizer.truncate(request.clientIp(), 64));
        entity.setUserAgent(AuditSanitizer.truncate(request.userAgent(), 512));
        entity.setBrowser(clientInfo.browser());
        entity.setOs(clientInfo.os());
        entity.setTraceId(StrUtil.blankToDefault(request.traceId(), "N/A"));
        entity.setArchived(false);
        loginLogMapper.insert(entity);

        alertSupport.evaluateLoginAlerts(entity);
        return entity.getId();
    }

    /**
     * 分页查询登录审计日志（强制按当前用户租户与数据权限隔离）。
     *
     * @param query 登录日志查询条件
     * @return 登录日志分页结果
     */
    @Override
    public PageResult<LoginLogView> queryLoginLogs(LoginLogQuery query) {
        LoginLogQuery q = query != null ? query : new LoginLogQuery();
        int safePage = Math.max(q.getPageNum(), 1);
        int safeSize = Math.min(Math.max(q.getPageSize(), 1), MAX_QUERY_PAGE_SIZE);
        LambdaQueryWrapper<AuditLoginLogEntity> wrapper = buildLoginLogQuery(q);
        Page<AuditLoginLogEntity> page = loginLogMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<LoginLogView> records = page.getRecords().stream().map(this::toLoginLogView).toList();
        return PageResult.of(records, page.getTotal(), safePage, safeSize);
    }

    /**
     * 带水印合规导出登录审计日志（单次最多导出 5000 条）。
     *
     * @param query    查询与导出格式参数
     * @param exporter 导出操作人
     * @return 导出文件载荷
     */
    @Override
    public ExportPayload exportLoginLogs(LoginLogQuery query, String exporter) {
        LoginLogQuery q = query != null ? query : new LoginLogQuery();
        LambdaQueryWrapper<AuditLoginLogEntity> wrapper = buildLoginLogQuery(q);
        Page<AuditLoginLogEntity> page = loginLogMapper.selectPage(new Page<>(1, MAX_EXPORT_ROWS), wrapper);
        List<LoginLogView> rows = page.getRecords().stream().map(this::toLoginLogView).toList();
        return archiveExportSupport.buildWatermarkedExport(
                new AuditArchiveExportSupport.ExportContext(
                        "login-logs", q.getFormat(), exporter, rows, AuditCategory.LOGIN_LOG)
        );
    }

    /**
     * 构建数据变更审计查询条件包装器（强制落实租户隔离与 SELF 数据权限过滤）。
     *
     * @param q 数据变更审计查询条件
     * @return 数据变更审计查询包装器
     */
    private LambdaQueryWrapper<AuditDataChangeEntity> buildDataChangeQuery(DataChangeQuery q) {
        UserContext user = UserContextHolder.requireUser();
        String tenantId = resolveTenantId(user);
        LambdaQueryWrapper<AuditDataChangeEntity> wrapper = new LambdaQueryWrapper<AuditDataChangeEntity>()
                .eq(AuditDataChangeEntity::getTenantId, tenantId)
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
        if (!user.canAccessAllOrgs() && user.effectiveDataScope() == DataScopeType.SELF) {
            wrapper.and(w -> w.eq(hasText(user.userId()), AuditDataChangeEntity::getActorId, user.userId())
                    .or().eq(hasText(user.username()), AuditDataChangeEntity::getActorName, user.username()));
        }
        return wrapper;
    }

    /**
     * 构建 Agent 审计轨迹查询条件包装器（强制落实租户隔离与 SELF 数据权限过滤）。
     *
     * @param q Agent 审计轨迹查询条件
     * @return Agent 审计轨迹查询包装器
     */
    private LambdaQueryWrapper<AuditAgentTraceEntity> buildAgentTraceQuery(AgentTraceQuery q) {
        UserContext user = UserContextHolder.requireUser();
        String tenantId = resolveTenantId(user);
        LambdaQueryWrapper<AuditAgentTraceEntity> wrapper = new LambdaQueryWrapper<AuditAgentTraceEntity>()
                .eq(AuditAgentTraceEntity::getTenantId, tenantId)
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
        applyAgentTraceDataScope(wrapper, user);
        return wrapper;
    }

    /**
     * 对 Agent 审计轨迹施加 SELF 范围约束。
     *
     * @param wrapper 查询条件包装器
     * @param user    当前登录用户上下文
     */
    private void applyAgentTraceDataScope(LambdaQueryWrapper<AuditAgentTraceEntity> wrapper, UserContext user) {
        if (!user.canAccessAllOrgs() && user.effectiveDataScope() == DataScopeType.SELF) {
            wrapper.and(w -> w.eq(hasText(user.userId()), AuditAgentTraceEntity::getActorId, user.userId())
                    .or().eq(hasText(user.username()), AuditAgentTraceEntity::getActorName, user.username()));
        }
    }

    /**
     * 构建登录审计日志查询条件包装器（强制落实租户隔离与数据权限过滤）。
     *
     * @param q 登录审计日志查询条件
     * @return 登录审计日志查询包装器
     */
    private LambdaQueryWrapper<AuditLoginLogEntity> buildLoginLogQuery(LoginLogQuery q) {
        UserContext user = UserContextHolder.requireUser();
        String tenantId = resolveTenantId(user);

        LambdaQueryWrapper<AuditLoginLogEntity> wrapper = new LambdaQueryWrapper<AuditLoginLogEntity>()
                .eq(AuditLoginLogEntity::getTenantId, tenantId)
                .eq(hasText(q.getEventType()), AuditLoginLogEntity::getEventType, q.getEventType())
                .eq(hasText(q.getLoginMethod()), AuditLoginLogEntity::getLoginMethod, q.getLoginMethod())
                .eq(hasText(q.getStatus()), AuditLoginLogEntity::getStatus, q.getStatus())
                .eq(hasText(q.getTraceId()), AuditLoginLogEntity::getTraceId, q.getTraceId())
                .ge(q.getStartTime() != null, AuditLoginLogEntity::getCreatedAt, q.getStartTime())
                .le(q.getEndTime() != null, AuditLoginLogEntity::getCreatedAt, q.getEndTime())
                .orderByDesc(AuditLoginLogEntity::getCreatedAt);

        if (hasText(q.getKeyword())) {
            String kw = q.getKeyword().trim();
            wrapper.and(w -> w.like(AuditLoginLogEntity::getUsername, kw)
                    .or().like(AuditLoginLogEntity::getClientIp, kw));
        }

        applyLoginDataScope(wrapper, user);
        return wrapper;
    }

    /**
     * 按当前用户数据权限范围约束登录审计日志可见范围（遵循 Fail-Closed 原则）。
     *
     * @param wrapper 查询条件包装器
     * @param user    当前登录用户上下文
     */
    private void applyLoginDataScope(LambdaQueryWrapper<AuditLoginLogEntity> wrapper, UserContext user) {
        if (user == null || !user.isAuthenticated()) {
            wrapper.apply("1 = 0");
            return;
        }
        if (user.canAccessAllOrgs()) {
            return;
        }
        UUID activeOrg = user.activeOrgUuid();
        if (user.effectiveDataScope() == DataScopeType.SELF) {
            applyLoginSelfFilter(wrapper, user, activeOrg);
            return;
        }
        Set<UUID> orgIds = user.allowedOrgUuids();
        if (!orgIds.isEmpty()) {
            wrapper.and(w -> {
                w.in(AuditLoginLogEntity::getOrgId, orgIds)
                        .or(own -> {
                            own.and(u -> u.eq(hasText(user.userId()), AuditLoginLogEntity::getUserId, user.userId())
                                    .or().eq(hasText(user.username()), AuditLoginLogEntity::getUsername, user.username()));
                            if (activeOrg != null) {
                                own.and(o -> o.isNull(AuditLoginLogEntity::getOrgId).or().eq(AuditLoginLogEntity::getOrgId, activeOrg));
                            } else {
                                own.isNull(AuditLoginLogEntity::getOrgId);
                            }
                        });
            });
        } else {
            applyLoginSelfFilter(wrapper, user, activeOrg);
        }
    }

    /**
     * 对登录审计日志查询施加仅本人可见过滤，若存在激活组织则限制在当前组织或无组织记录内。
     *
     * @param wrapper   查询条件包装器
     * @param user      当前登录用户上下文
     * @param activeOrg 当前激活组织 ID（可为空）
     */
    private void applyLoginSelfFilter(LambdaQueryWrapper<AuditLoginLogEntity> wrapper, UserContext user, UUID activeOrg) {
        wrapper.and(w -> w.eq(hasText(user.userId()), AuditLoginLogEntity::getUserId, user.userId())
                .or().eq(hasText(user.username()), AuditLoginLogEntity::getUsername, user.username()));
        if (activeOrg != null) {
            wrapper.and(w -> w.isNull(AuditLoginLogEntity::getOrgId).or().eq(AuditLoginLogEntity::getOrgId, activeOrg));
        }
    }

    /**
     * 从用户上下文解析租户标识，缺失时回退至默认租户。
     *
     * @param user 当前登录用户上下文
     * @return 租户标识
     */
    private String resolveTenantId(UserContext user) {
        return (user != null && hasText(user.tenantId()))
                ? user.tenantId().trim()
                : TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 将登录审计日志实体转换为前端展示视图对象。
     *
     * @param e 登录审计日志实体
     * @return 登录审计日志视图对象
     */
    private LoginLogView toLoginLogView(AuditLoginLogEntity e) {
        return new LoginLogView(
                e.getId(), e.getTenantId(), e.getOrgId(), e.getUserId(), e.getUsername(),
                e.getEventType(), e.getLoginMethod(), e.getClientId(), e.getStatus(), e.getFailureReason(),
                e.getClientIp(), e.getUserAgent(), e.getBrowser(), e.getOs(),
                e.getTraceId(), e.getArchived(), e.getCreatedAt()
        );
    }

    /**
     * 安全解析 UUID 字符串，格式非法或为空时返回 {@code null}。
     *
     * @param raw 原始 UUID 字符串
     * @return 解析后的 UUID 或 {@code null}
     */
    private UUID parseUuidOrNull(String raw) {
        if (!hasText(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            log.debug("忽略数据权限范围中格式非法的 UUID 字符串: {}", raw);
            return null;
        }
    }

    /**
     * 将数据变更审计实体转换为前端展示视图对象，并在存在变更前后快照时按需实时计算字段级 Diff。
     *
     * @param e 数据变更审计实体
     * @return 数据变更审计视图对象
     */
    private DataChangeView toDataChangeView(AuditDataChangeEntity e) {
        Map<String, Object> beforeMap = fromJsonMap(e.getBeforeData());
        Map<String, Object> afterMap = fromJsonMap(e.getAfterData());
        List<AuditDiffUtil.FieldDiff> changedFields = (beforeMap != null || afterMap != null)
                ? AuditDiffUtil.diff(beforeMap, afterMap)
                : List.of();
        return new DataChangeView(
                e.getId(), e.getSeqNo(), e.getTenantId(), e.getBizModule(), e.getBizTable(), e.getBizId(),
                e.getAction(), e.getActorType(), e.getActorId(), e.getActorName(), e.getActorRole(),
                e.getTraceId(), e.getSessionId(), e.getClientIp(), e.getRequestUri(),
                beforeMap, afterMap, changedFields,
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
     * 将对象序列化为 JSON 字符串。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    private String toJson(Object value) {
        return JsonSupport.toJson(objectMapper, value, null);
    }

    /**
     * 将审计 JSON 字符串反序列化为键值映射，解析失败时记录告警并返回 {@code null}。
     *
     * @param json JSON 字符串
     * @return 键值映射或 {@code null}
     */
    private Map<String, Object> fromJsonMap(String json) {
        if (!hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            log.warn("审计 JSON 反序列化为 Map 失败: {}", ex.getMessage(), ex);
            return null;
        }
    }

    /**
     * 判断字符串是否包含非空白字符。
     *
     * @param val 待校验字符串
     * @return 非空白返回 {@code true}
     */
    private static boolean hasText(String val) {
        return val != null && !val.isBlank();
    }
}
