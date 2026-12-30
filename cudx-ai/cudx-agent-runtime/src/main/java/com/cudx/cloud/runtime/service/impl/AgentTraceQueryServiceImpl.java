package com.cudx.cloud.runtime.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.runtime.constant.TraceConstants;
import com.cudx.cloud.runtime.dto.AgentTraceDtos;
import com.cudx.cloud.runtime.dto.AgentTraceRunQuery;
import com.cudx.cloud.runtime.entity.AgentTraceRunEntity;
import com.cudx.cloud.runtime.entity.AgentTraceSpanEntity;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.mapper.AgentTraceRunMapper;
import com.cudx.cloud.runtime.mapper.AgentTraceSpanMapper;
import com.cudx.cloud.runtime.service.AgentTraceQueryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Agent Trace Explorer 查询、指标聚合与评测用例转换服务实现。
 */
@Slf4j
@Service
public class AgentTraceQueryServiceImpl implements AgentTraceQueryService {

    private static final int MAX_METRICS_HOURS = 720;

    private final AgentTraceRunMapper runMapper;
    private final AgentTraceSpanMapper spanMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造 Agent Trace 查询服务实现。
     */
    public AgentTraceQueryServiceImpl(
            AgentTraceRunMapper runMapper,
            AgentTraceSpanMapper spanMapper,
            ObjectMapper objectMapper
    ) {
        this.runMapper = runMapper;
        this.spanMapper = spanMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public PageResult<AgentTraceDtos.TraceRunSummary> pageRuns(AgentTraceRunQuery query) {
        UserContext user = UserContextHolder.requireUser();
        AgentTraceRunQuery effective = query != null ? query : new AgentTraceRunQuery();
        int pageNum = Math.max(1, effective.getPageNum());
        int pageSize = Math.min(TraceConstants.MAX_PAGE_SIZE,
                Math.max(1, effective.getPageSize() > 0 ? effective.getPageSize() : TraceConstants.DEFAULT_PAGE_SIZE));

        LambdaQueryWrapper<AgentTraceRunEntity> qw = new LambdaQueryWrapper<AgentTraceRunEntity>()
                .eq(AgentTraceRunEntity::getTenantId, user.tenantId());
        applyDataScope(qw, user);
        applyFilterConditions(qw, effective);
        qw.orderByDesc(AgentTraceRunEntity::getStartedAt);

        Page<AgentTraceRunEntity> page = runMapper.selectPage(new Page<>(pageNum, pageSize), qw);
        List<AgentTraceDtos.TraceRunSummary> records = page.getRecords().stream()
                .map(this::toRunSummary)
                .toList();
        return PageResult.of(records, page.getTotal(), pageNum, pageSize);
    }

    @Override
    public AgentTraceDtos.TraceRunDetail getRunDetail(String runId) {
        UserContext user = UserContextHolder.requireUser();
        AgentTraceRunEntity run = findAuthorizedRun(runId, user);
        List<AgentTraceSpanEntity> rawSpans = spanMapper.selectList(
                new LambdaQueryWrapper<AgentTraceSpanEntity>()
                        .eq(AgentTraceSpanEntity::getRunId, run.getRunId())
                        .eq(AgentTraceSpanEntity::getTenantId, user.tenantId())
                        .orderByAsc(AgentTraceSpanEntity::getStartedAt)
                        .orderByAsc(AgentTraceSpanEntity::getSeqNo)
        );

        long runStartEpoch = run.getStartedAt() != null ? run.getStartedAt().toInstant().toEpochMilli() : 0L;
        List<AgentTraceDtos.TraceSpanNode> roots = buildSpanTree(rawSpans, runStartEpoch);
        List<AgentTraceDtos.TraceSpanNode> flatOrdered = new ArrayList<>(rawSpans.size());
        flattenTree(roots, flatOrdered);

        return new AgentTraceDtos.TraceRunDetail(toRunSummary(run), flatOrdered, roots);
    }

    @Override
    public AgentTraceDtos.TraceMetricsOverview getMetricsOverview(Integer hours, String agentCode) {
        UserContext user = UserContextHolder.requireUser();
        String tenantId = UserContextHolder.requireTenantId();
        int rangeHours = (hours != null && hours > 0)
                ? Math.min(MAX_METRICS_HOURS, hours)
                : TraceConstants.DEFAULT_METRICS_HOURS;
        OffsetDateTime endTime = OffsetDateTime.now();
        OffsetDateTime startTime = endTime.minusHours(rangeHours);
        String bucket = rangeHours <= TraceConstants.HOURLY_BUCKET_MAX_HOURS ? "hour" : "day";

        String trimmedAgent = (agentCode != null && !agentCode.isBlank()) ? agentCode.trim() : null;
        boolean dataScopeAll = user.canAccessAllOrgs();
        Set<UUID> allowedOrgs = (!dataScopeAll && user.effectiveDataScope() != DataScopeType.SELF)
                ? user.allowedOrgUuids()
                : Set.of();
        AgentTraceRunMapper.MetricsQueryParam queryParam = new AgentTraceRunMapper.MetricsQueryParam(
                tenantId, startTime, endTime, trimmedAgent, bucket,
                dataScopeAll, allowedOrgs, user.userId(), user.activeOrgUuid()
        );
        Map<String, Object> summary = runMapper.selectMetricsSummary(queryParam);
        List<Map<String, Object>> trendRows = runMapper.selectMetricsTrend(queryParam);

        long totalRuns = toLong(summary, "total_runs");
        long successRuns = toLong(summary, "success_runs");
        long errorRuns = toLong(summary, "error_runs");
        long hitlRuns = toLong(summary, "hitl_runs");
        long totalToolCalls = toLong(summary, "total_tool_calls");
        long totalToolErrors = toLong(summary, "total_tool_errors");
        long totalRagCalls = toLong(summary, "total_rag_calls");
        long ragHitRuns = toLong(summary, "rag_hit_runs");
        long ragActiveRuns = toLong(summary, "rag_active_runs");

        double taskSuccessRate = ratioPercent(successRuns, totalRuns);
        double modelErrorRate = ratioPercent(errorRuns, totalRuns);
        double toolSuccessRate = totalToolCalls > 0
                ? ratioPercent(Math.max(0L, totalToolCalls - totalToolErrors), totalToolCalls) : 100.0;
        double ragHitRate = ragActiveRuns > 0 ? ratioPercent(ragHitRuns, ragActiveRuns) : 0.0;

        List<AgentTraceDtos.TraceMetricsTrendPoint> trend = trendRows.stream()
                .map(row -> new AgentTraceDtos.TraceMetricsTrendPoint(
                        String.valueOf(row.getOrDefault("bucket_label", "")),
                        toLong(row, "total_runs"),
                        toLong(row, "success_runs"),
                        toLong(row, "error_runs"),
                        round2(toDouble(row, "avg_ttft_ms")),
                        round2(toDouble(row, "avg_duration_ms")),
                        toLong(row, "total_tokens"),
                        toDecimal(row, "total_cost")
                ))
                .toList();

        return new AgentTraceDtos.TraceMetricsOverview(
                rangeHours,
                bucket,
                totalRuns,
                successRuns,
                errorRuns,
                hitlRuns,
                taskSuccessRate,
                modelErrorRate,
                round2(toDouble(summary, "ttft_p50_ms")),
                round2(toDouble(summary, "ttft_p95_ms")),
                round2(toDouble(summary, "ttft_p99_ms")),
                round2(toDouble(summary, "avg_duration_ms")),
                round2(toDouble(summary, "p95_duration_ms")),
                totalToolCalls,
                totalToolErrors,
                toolSuccessRate,
                totalRagCalls,
                ragHitRate,
                toLong(summary, "total_prompt_tokens"),
                toLong(summary, "total_completion_tokens"),
                toLong(summary, "total_cached_tokens"),
                toLong(summary, "total_tokens"),
                toDecimal(summary, "total_cost"),
                trend
        );
    }

    @Override
    public AgentTraceDtos.TraceEvalCaseExport exportEvalCase(String runId) {
        AgentTraceDtos.TraceRunDetail detail = getRunDetail(runId);
        AgentTraceDtos.TraceRunSummary run = detail.run();

        String userInput = run.inputPreview() != null ? run.inputPreview() : "";
        String actualOutput = run.outputPreview() != null ? run.outputPreview() : "";
        Set<String> invokedTools = new LinkedHashSet<>();
        List<Map<String, Object>> toolAssertions = new ArrayList<>();
        Set<String> retrievedSources = new LinkedHashSet<>();

        for (AgentTraceDtos.TraceSpanNode span : detail.spans()) {
            if (TraceSpanType.USER_INPUT.name().equals(span.spanType()) && span.inputPayload() != null) {
                Object msg = span.inputPayload().get("message");
                if (msg != null && !String.valueOf(msg).isBlank()) {
                    userInput = String.valueOf(msg);
                }
            } else if (TraceSpanType.FINAL_RESPONSE.name().equals(span.spanType()) && span.outputPayload() != null) {
                Object content = span.outputPayload().get("content");
                if (content != null && !String.valueOf(content).isBlank()) {
                    actualOutput = String.valueOf(content);
                }
            } else if (TraceSpanType.TOOL_CALL.name().equals(span.spanType()) && span.toolName() != null) {
                invokedTools.add(span.toolName());
                Map<String, Object> assertion = new LinkedHashMap<>();
                assertion.put("toolName", span.toolName());
                assertion.put("expectedParams", span.inputPayload() != null ? span.inputPayload() : Map.of());
                assertion.put("observedStatus", span.status());
                toolAssertions.add(assertion);
            } else if (TraceSpanType.RAG_RETRIEVAL.name().equals(span.spanType()) && span.outputPayload() != null) {
                Object hitsObj = span.outputPayload().get("hits");
                if (hitsObj instanceof List<?> hits) {
                    for (Object h : hits) {
                        if (h instanceof Map<?, ?> hm) {
                            Object src = hm.get("source");
                            if (src != null && !String.valueOf(src).isBlank()) {
                                retrievedSources.add(String.valueOf(src));
                            }
                        }
                    }
                }
            }
        }

        String title = userInput.length() > 40 ? userInput.substring(0, 40) + "..." : userInput;
        if (title.isBlank()) {
            title = "Trace-" + run.runId();
        }

        Map<String, Object> evalCaseObj = new LinkedHashMap<>();
        evalCaseObj.put("sourceRunId", run.runId());
        evalCaseObj.put("title", title);
        evalCaseObj.put("agentCode", run.agentCode());
        evalCaseObj.put("modelName", run.modelName());
        evalCaseObj.put("promptVersion", run.promptVersion());
        evalCaseObj.put("input", userInput);
        evalCaseObj.put("referenceOutput", actualOutput);
        evalCaseObj.put("expectedTools", new ArrayList<>(invokedTools));
        evalCaseObj.put("toolAssertions", toolAssertions);
        evalCaseObj.put("expectedSources", new ArrayList<>(retrievedSources));
        evalCaseObj.put("tags", run.hasError() ? List.of("bad-case", "from-trace") : List.of("from-trace"));
        String jsonlLine = JsonSupport.toJson(objectMapper, evalCaseObj, "{}");

        return new AgentTraceDtos.TraceEvalCaseExport(
                run.runId(),
                title,
                run.agentCode(),
                run.modelName(),
                run.promptVersion(),
                userInput,
                actualOutput,
                new ArrayList<>(invokedTools),
                toolAssertions,
                new ArrayList<>(retrievedSources),
                run.totalDurationMs(),
                run.estimatedCost(),
                jsonlLine
        );
    }

    /**
     * 按租户与数据权限查询并校验指定的 Run 轨迹记录，无权或不存在时抛出业务异常。
     *
     * @param runId 运行任务 ID
     * @param user  当前用户上下文
     * @return 已授权的 Run 轨迹实体
     */
    private AgentTraceRunEntity findAuthorizedRun(String runId, UserContext user) {
        if (runId == null || runId.isBlank()) {
            // runId 不能为空
            throw BusinessException.of(RuntimeErrorCode.TRACE_RUN_ID_REQUIRED);
        }
        AgentTraceRunEntity run = runMapper.selectOne(new LambdaQueryWrapper<AgentTraceRunEntity>()
                .eq(AgentTraceRunEntity::getRunId, runId.trim())
                .eq(AgentTraceRunEntity::getTenantId, user.tenantId()));
        if (run == null) {
            // 未找到对应的运行轨迹记录
            throw BusinessException.of(RuntimeErrorCode.TRACE_RUN_NOT_FOUND);
        }
        if (!isRunAuthorized(run, user)) {
            // 无权查看该运行轨迹
            throw BusinessException.of(RuntimeErrorCode.TRACE_RUN_ACCESS_DENIED);
        }
        return run;
    }

    /**
     * 校验当前用户是否在数据权限范围内可访问指定 Run 记录。
     *
     * @param run  Run 轨迹实体
     * @param user 当前用户上下文
     * @return 允许访问返回 {@code true}
     */
    private boolean isRunAuthorized(AgentTraceRunEntity run, UserContext user) {
        return DataScopeValidator.canAccess(user, run.getOrgId(), run.getUserId());
    }

    /**
     * 向 Run 查询条件注入当前用户的数据范围隔离约束。
     *
     * @param qw   MyBatis-Plus 查询构造器
     * @param user 当前用户上下文
     */
    private void applyDataScope(LambdaQueryWrapper<AgentTraceRunEntity> qw, UserContext user) {
        DataScopeHelper.apply(qw, user, AgentTraceRunEntity::getOrgId, AgentTraceRunEntity::getUserId);
    }

    /**
     * 将前端传入的多维筛选条件组装至 Run 查询构造器。
     *
     * @param qw MyBatis-Plus 查询构造器
     * @param q  轨迹筛选参数
     */
    private void applyFilterConditions(LambdaQueryWrapper<AgentTraceRunEntity> qw, AgentTraceRunQuery q) {
        OffsetDateTime start = tryParseTime(q.getStartTime());
        OffsetDateTime end = tryParseTime(q.getEndTime());
        if (start != null) {
            qw.ge(AgentTraceRunEntity::getStartedAt, start);
        }
        if (end != null) {
            qw.le(AgentTraceRunEntity::getStartedAt, end);
        }
        if (q.getAgentCode() != null && !q.getAgentCode().isBlank()) {
            qw.like(AgentTraceRunEntity::getAgentCode, q.getAgentCode().trim());
        }
        if (q.getAgentVersion() != null && !q.getAgentVersion().isBlank()) {
            qw.eq(AgentTraceRunEntity::getAgentVersion, q.getAgentVersion().trim());
        }
        if (q.getUserKeyword() != null && !q.getUserKeyword().isBlank()) {
            String uk = q.getUserKeyword().trim();
            qw.and(w -> w.like(AgentTraceRunEntity::getUsername, uk)
                    .or()
                    .eq(AgentTraceRunEntity::getUserId, uk));
        }
        if (q.getModelName() != null && !q.getModelName().isBlank()) {
            qw.like(AgentTraceRunEntity::getModelName, q.getModelName().trim());
        }
        if (q.getStatus() != null && !q.getStatus().isBlank()) {
            qw.eq(AgentTraceRunEntity::getStatus, q.getStatus().trim());
        }
        if (q.getSourceScene() != null && !q.getSourceScene().isBlank()) {
            qw.eq(AgentTraceRunEntity::getSourceScene, q.getSourceScene().trim());
        }
        if (q.getMinDurationMs() != null && q.getMinDurationMs() > 0) {
            qw.ge(AgentTraceRunEntity::getTotalDurationMs, q.getMinDurationMs());
        }
        if (Boolean.TRUE.equals(q.getHasError())) {
            qw.eq(AgentTraceRunEntity::getHasError, true);
        }
        if (Boolean.TRUE.equals(q.getHasHitl())) {
            qw.eq(AgentTraceRunEntity::getHasHitl, true);
        }
        if (q.getKeyword() != null && !q.getKeyword().isBlank()) {
            String kw = q.getKeyword().trim();
            qw.and(w -> w.eq(AgentTraceRunEntity::getRunId, kw)
                    .or().eq(AgentTraceRunEntity::getTraceId, kw)
                    .or().like(AgentTraceRunEntity::getInputPreview, kw)
                    .or().like(AgentTraceRunEntity::getOutputPreview, kw));
        }
    }

    /**
     * 将平铺的 Span 列表按父子关系组装为树形结构，并兼容历史平级轨迹数据的 LLM 嵌套推断。
     *
     * @param rawSpans      原始 Span 实体列表
     * @param runStartEpoch Run 起始时间戳（毫秒）
     * @return 顶层 Span 树节点列表
     */
    private List<AgentTraceDtos.TraceSpanNode> buildSpanTree(List<AgentTraceSpanEntity> rawSpans, long runStartEpoch) {
        Map<String, List<AgentTraceSpanEntity>> childrenMap = new LinkedHashMap<>();
        Set<String> allIds = new LinkedHashSet<>();
        List<AgentTraceSpanEntity> llmSpans = new ArrayList<>();
        for (AgentTraceSpanEntity s : rawSpans) {
            allIds.add(s.getSpanId());
            if (TraceSpanType.LLM_CALL.name().equals(s.getSpanType())) {
                llmSpans.add(s);
            }
        }
        List<AgentTraceSpanEntity> roots = new ArrayList<>();
        for (AgentTraceSpanEntity s : rawSpans) {
            String pid = s.getParentSpanId();
            if (pid == null || pid.isBlank() || !allIds.contains(pid) || Objects.equals(pid, s.getSpanId())) {
                roots.add(s);
            } else {
                String effectivePid = inferEnclosingLlmParent(s, pid, llmSpans);
                childrenMap.computeIfAbsent(effectivePid, k -> new ArrayList<>()).add(s);
            }
        }
        List<AgentTraceDtos.TraceSpanNode> result = new ArrayList<>(roots.size());
        for (AgentTraceSpanEntity root : roots) {
            result.add(toSpanNode(root, childrenMap, runStartEpoch, 0));
        }
        return result;
    }

    /**
     * 兼容历史已落库的平级轨迹数据：若工具/检索/审批 Span 与某条 {@code LLM_CALL} 共享同一父节点，
     * 且其执行时间窗口完整落在该 {@code LLM_CALL} 内部，则将其归属为该 {@code LLM_CALL} 的子节点。
     *
     * @param span            当前待归属的 Span 实体
     * @param currentParentId 当前记录的父 Span ID
     * @param llmSpans        本次运行中的全部 LLM 调用 Span 列表
     * @return 推断后的有效父 Span ID
     */
    private String inferEnclosingLlmParent(
            AgentTraceSpanEntity span,
            String currentParentId,
            List<AgentTraceSpanEntity> llmSpans
    ) {
        if (llmSpans.isEmpty() || !isNestableUnderLlm(span.getSpanType()) || span.getStartedAt() == null) {
            return currentParentId;
        }
        long spanStart = span.getStartedAt().toInstant().toEpochMilli();
        long spanEnd = span.getEndedAt() != null ? span.getEndedAt().toInstant().toEpochMilli() : spanStart;

        AgentTraceSpanEntity bestMatch = null;
        long bestDuration = Long.MAX_VALUE;
        for (AgentTraceSpanEntity llm : llmSpans) {
            if (!Objects.equals(currentParentId, llm.getParentSpanId())
                    || Objects.equals(span.getSpanId(), llm.getSpanId())
                    || llm.getStartedAt() == null
                    || llm.getEndedAt() == null) {
                continue;
            }
            long llmStart = llm.getStartedAt().toInstant().toEpochMilli();
            long llmEnd = llm.getEndedAt().toInstant().toEpochMilli();
            if (spanStart >= llmStart && spanEnd <= llmEnd) {
                long llmDur = llmEnd - llmStart;
                if (llmDur < bestDuration) {
                    bestDuration = llmDur;
                    bestMatch = llm;
                }
            }
        }
        return bestMatch != null ? bestMatch.getSpanId() : currentParentId;
    }

    /**
     * 判断 Span 类型是否允许在时间窗口推断中归属为 {@code LLM_CALL} 的子节点。
     *
     * @param spanType Span 类型名称
     * @return 可嵌套在 LLM 下返回 {@code true}
     */
    private boolean isNestableUnderLlm(String spanType) {
        return TraceSpanType.RAG_RETRIEVAL.name().equals(spanType)
                || TraceSpanType.TOOL_CALL.name().equals(spanType)
                || TraceSpanType.HITL_APPROVAL.name().equals(spanType);
    }

    /**
     * 递归将 Span 实体及其子节点转换为前端展示用的树节点 DTO。
     *
     * @param entity        当前 Span 实体
     * @param childrenMap   父 Span ID 到子 Span 列表的映射
     * @param runStartEpoch Run 起始时间戳（毫秒）
     * @param depth         当前树深度（从 0 开始）
     * @return 树节点 DTO
     */
    private AgentTraceDtos.TraceSpanNode toSpanNode(
            AgentTraceSpanEntity entity,
            Map<String, List<AgentTraceSpanEntity>> childrenMap,
            long runStartEpoch,
            int depth
    ) {
        List<AgentTraceSpanEntity> childEntities = childrenMap.getOrDefault(entity.getSpanId(), List.of());
        List<AgentTraceDtos.TraceSpanNode> childNodes = new ArrayList<>(childEntities.size());
        for (AgentTraceSpanEntity child : childEntities) {
            childNodes.add(toSpanNode(child, childrenMap, runStartEpoch, depth + 1));
        }
        long spanStartEpoch = entity.getStartedAt() != null ? entity.getStartedAt().toInstant().toEpochMilli() : runStartEpoch;
        long offsetMs = runStartEpoch > 0 ? Math.max(0L, spanStartEpoch - runStartEpoch) : 0L;

        return new AgentTraceDtos.TraceSpanNode(
                entity.getSpanId(),
                entity.getParentSpanId(),
                entity.getSpanType(),
                entity.getSpanName(),
                entity.getStatus(),
                entity.getSeqNo() != null ? entity.getSeqNo() : 0,
                depth,
                offsetMs,
                entity.getDurationMs() != null ? entity.getDurationMs() : 0L,
                entity.getTtftMs(),
                entity.getStartedAt(),
                entity.getEndedAt(),
                entity.getModelName(),
                entity.getPromptVersion(),
                safeLong(entity.getPromptTokens()),
                safeLong(entity.getCompletionTokens()),
                safeLong(entity.getCachedTokens()),
                safeLong(entity.getTotalTokens()),
                entity.getEstimatedCost() != null ? entity.getEstimatedCost() : BigDecimal.ZERO,
                entity.getToolName(),
                Boolean.TRUE.equals(entity.getIdempotentHit()),
                entity.getRagHitCount(),
                entity.getErrorCode(),
                entity.getErrorMessage(),
                JsonSupport.readMap(objectMapper, entity.getInputPayload()),
                JsonSupport.readMap(objectMapper, entity.getOutputPayload()),
                JsonSupport.readMap(objectMapper, entity.getMetadata()),
                childNodes
        );
    }

    /**
     * 深度优先遍历 Span 树并将节点按展示顺序平铺至目标列表。
     *
     * @param nodes  当前层节点列表
     * @param target 平铺输出目标列表
     */
    private void flattenTree(List<AgentTraceDtos.TraceSpanNode> nodes, List<AgentTraceDtos.TraceSpanNode> target) {
        for (AgentTraceDtos.TraceSpanNode node : nodes) {
            target.add(node);
            if (node.children() != null && !node.children().isEmpty()) {
                flattenTree(node.children(), target);
            }
        }
    }

    /**
     * 将 Run 轨迹实体转换为列表摘要 DTO。
     *
     * @param e Run 轨迹实体
     * @return Run 摘要 DTO
     */
    private AgentTraceDtos.TraceRunSummary toRunSummary(AgentTraceRunEntity e) {
        return new AgentTraceDtos.TraceRunSummary(
                e.getRunId(),
                e.getTraceId(),
                e.getSessionId(),
                e.getSourceScene(),
                e.getAgentAppId(),
                e.getAgentCode(),
                e.getAgentVersion(),
                e.getPromptVersion(),
                e.getModelName(),
                e.getProviderType(),
                e.getUserId(),
                e.getUsername(),
                e.getStatus(),
                e.getErrorMessage(),
                Boolean.TRUE.equals(e.getHasError()),
                Boolean.TRUE.equals(e.getHasHitl()),
                e.getInputPreview(),
                e.getOutputPreview(),
                e.getTtftMs(),
                safeLong(e.getTotalDurationMs()),
                safeLong(e.getPromptTokens()),
                safeLong(e.getCompletionTokens()),
                safeLong(e.getCachedTokens()),
                safeLong(e.getTotalTokens()),
                e.getEstimatedCost() != null ? e.getEstimatedCost() : BigDecimal.ZERO,
                safeInt(e.getSpanCount()),
                safeInt(e.getToolCallCount()),
                safeInt(e.getToolErrorCount()),
                safeInt(e.getRagCallCount()),
                safeInt(e.getRagHitCount()),
                e.getStartedAt(),
                e.getEndedAt()
        );
    }

    /**
     * 尝试解析 ISO-8601 格式的带时区时间字符串，解析失败时返回 {@code null}。
     *
     * @param raw 原始时间字符串
     * @return 解析后的 {@link OffsetDateTime}，无效时返回 {@code null}
     */
    private OffsetDateTime tryParseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(raw.trim());
        } catch (Exception ex) {
            log.debug("解析筛选时间失败，已忽略该条件: raw={}, reason={}", raw, ex.getMessage());
            return null;
        }
    }

    /**
     * 尝试解析 UUID 字符串，格式非法或为空时返回 {@code null}。
     *
     * @param raw 原始字符串
     * @return 解析后的 {@link UUID}，无效时返回 {@code null}
     */
    private UUID tryParseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 空安全获取长整型值，{@code null} 时返回 0。
     *
     * @param val 包装长整型
     * @return 非空长整型值
     */
    private static long safeLong(Long val) {
        return val != null ? val : 0L;
    }

    /**
     * 空安全获取整型值，{@code null} 时返回 0。
     *
     * @param val 包装整型
     * @return 非空整型值
     */
    private static int safeInt(Integer val) {
        return val != null ? val : 0;
    }

    /**
     * 从聚合查询结果 Map 中提取指定键的长整型值。
     *
     * @param map 聚合结果 Map
     * @param key 字段名
     * @return 长整型值，缺失或非数字时返回 0
     */
    private static long toLong(Map<String, Object> map, String key) {
        if (map == null) {
            return 0L;
        }
        Object v = map.get(key);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    /**
     * 从聚合查询结果 Map 中提取指定键的双精度浮点值。
     *
     * @param map 聚合结果 Map
     * @param key 字段名
     * @return 双精度值，缺失或非数字时返回 0.0
     */
    private static double toDouble(Map<String, Object> map, String key) {
        if (map == null) {
            return 0.0;
        }
        Object v = map.get(key);
        return v instanceof Number n ? n.doubleValue() : 0.0;
    }

    /**
     * 从聚合查询结果 Map 中提取指定键的高精度小数金额（保留 6 位小数）。
     *
     * @param map 聚合结果 Map
     * @param key 字段名
     * @return {@link BigDecimal} 数值，缺失时返回 {@link BigDecimal#ZERO}
     */
    private static BigDecimal toDecimal(Map<String, Object> map, String key) {
        if (map == null) {
            return BigDecimal.ZERO;
        }
        Object v = map.get(key);
        if (v instanceof BigDecimal bd) {
            return bd;
        }
        if (v instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue()).setScale(6, RoundingMode.HALF_UP);
        }
        return BigDecimal.ZERO;
    }

    /**
     * 计算百分比并保留两位小数，分母非正数时返回 0.0。
     *
     * @param numerator   分子
     * @param denominator 分母
     * @return 百分比数值（0~100）
     */
    private static double ratioPercent(long numerator, long denominator) {
        if (denominator <= 0) {
            return 0.0;
        }
        return round2((numerator * 100.0) / denominator);
    }

    /**
     * 将双精度浮点数按四舍五入保留两位小数。
     *
     * @param value 原始数值
     * @return 保留两位小数后的结果
     */
    private static double round2(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
