package com.cudx.cloud.retrieval.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.retrieval.constant.RagEvalConstants;
import com.cudx.cloud.retrieval.dto.RagEvalRequests;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.entity.RagEvalDatasetEntity;
import com.cudx.cloud.retrieval.entity.RagEvalQueryEntity;
import com.cudx.cloud.retrieval.entity.RagEvalResultEntity;
import com.cudx.cloud.retrieval.entity.RagEvalRunEntity;
import com.cudx.cloud.retrieval.enums.EvalRunStatus;
import com.cudx.cloud.retrieval.enums.RetrievalErrorCode;
import com.cudx.cloud.retrieval.mapper.RagEvalQueryMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalResultMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalRunMapper;
import com.cudx.cloud.retrieval.model.CandidateTrace;
import com.cudx.cloud.retrieval.model.GoldDocTrace;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.pipeline.RetrievalPipeline;
import com.cudx.cloud.retrieval.service.RagEvalAnalyzer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * RAG 评测异步执行、原子落库、指标重算、人工复核、实验对比与导出协作者。
 */
@Slf4j
final class RagEvalRunExecutionSupport {

    private static final DateTimeFormatter RUN_TIME_FMT = DateTimeFormatter.ofPattern("MMdd-HHmm");
    private static final String JSONB_MAPPING = "typeHandler=com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler";

    private final RagEvalQueryMapper queryMapper;
    private final RagEvalRunMapper runMapper;
    private final RagEvalResultMapper resultMapper;
    private final RetrievalPipeline retrievalPipeline;
    private final RagEvalAnalyzer analyzer;
    private final RagEvalViewAndLookupSupport viewAndLookup;
    private final ExecutorService evalExecutor;
    private final Map<UUID, AtomicBoolean> cancelFlags;
    private final Supplier<TransactionTemplate> transactionTemplateSupplier;

    /**
     * 构造 RAG 评测异步执行与归因复核协作者。
     *
     * @param queryMapper                 评测问句持久化接口
     * @param runMapper                   评测实验持久化接口
     * @param resultMapper                评测明细持久化接口
     * @param retrievalPipeline           检索链路执行器
     * @param analyzer                    评测指标与归因分析器
     * @param viewAndLookup               实体校验与视图辅助协作者
     * @param evalExecutor                评测虚拟线程执行器
     * @param cancelFlags                 运行中实验取消标记映射
     * @param transactionTemplateSupplier 编程式事务模板动态读取器
     */
    RagEvalRunExecutionSupport(RagEvalQueryMapper queryMapper,
                               RagEvalRunMapper runMapper,
                               RagEvalResultMapper resultMapper,
                               RetrievalPipeline retrievalPipeline,
                               RagEvalAnalyzer analyzer,
                               RagEvalViewAndLookupSupport viewAndLookup,
                               ExecutorService evalExecutor,
                               Map<UUID, AtomicBoolean> cancelFlags,
                               Supplier<TransactionTemplate> transactionTemplateSupplier) {
        this.queryMapper = queryMapper;
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.retrievalPipeline = retrievalPipeline;
        this.analyzer = analyzer;
        this.viewAndLookup = viewAndLookup;
        this.evalExecutor = evalExecutor;
        this.cancelFlags = cancelFlags;
        this.transactionTemplateSupplier = transactionTemplateSupplier;
    }

    /**
     * 异步评测任务执行上下文。
     *
     * @param runId           评测实验 ID
     * @param user            发起评测的用户上下文
     * @param kb              目标知识库实体
     * @param queries         待评测问句列表
     * @param retrievalConfig 生效的知识库检索配置
     * @param topK            返回结果数上限
     * @param traceTopN       候选追踪截断上限
     * @param cancelFlag      本地取消标记
     */
    record RunExecutionContext(
            UUID runId,
            UserContext user,
            KnowledgeBaseEntity kb,
            List<RagEvalQueryEntity> queries,
            KbRetrievalConfig retrievalConfig,
            int topK,
            int traceTopN,
            AtomicBoolean cancelFlag
    ) {
    }

    /**
     * 发起一轮 RAG 检索评测实验，并在当前事务提交后调度异步评测任务。
     *
     * @param req 发起评测实验请求
     * @return 新建评测实验视图
     */
    Map<String, Object> startRun(RagEvalRequests.StartEvalRunRequest req) {
        UserContext user = viewAndLookup.requireUser();
        if (req == null || req.datasetId() == null) {
            // 请选择评测集
            throw BusinessException.of(RetrievalErrorCode.EVAL_DATASET_REQUIRED);
        }
        // 获取评测集共享锁，与 deleteDataset 的排他锁互斥，防止删除期间创建孤立实验
        runMapper.lockDatasetShared(req.datasetId());
        RagEvalDatasetEntity dataset = viewAndLookup.requireDataset(user.tenantId(), req.datasetId());
        UUID targetKbId = req.kbId() != null ? req.kbId() : dataset.getKbId();
        KnowledgeBaseEntity kb = viewAndLookup.requireKb(user.tenantId(), targetKbId);

        List<RagEvalQueryEntity> queries = queryMapper.selectList(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                .eq(RagEvalQueryEntity::getDatasetId, dataset.getId())
                .orderByAsc(RagEvalQueryEntity::getCreatedAt));
        if (queries.isEmpty()) {
            // 当前评测集暂无 Query 条目，请先导入评测数据
            throw BusinessException.of(RetrievalErrorCode.EVAL_DATASET_NO_QUERIES);
        }

        KbRetrievalConfig baseCfg = viewAndLookup.parseRetrievalConfig(kb.getRetrievalConfig());
        int topK = req.topK() != null && req.topK() > 0 ? Math.min(req.topK(), 50) : RagEvalConstants.DEFAULT_EVAL_TOP_K;
        KbRetrievalConfig effectiveCfg = new KbRetrievalConfig(
                req.vectorWeight() != null ? req.vectorWeight() : baseCfg.resolvedVectorWeight(),
                req.keywordWeight() != null ? req.keywordWeight() : baseCfg.resolvedKeywordWeight(),
                req.minScoreThreshold() != null ? req.minScoreThreshold() : baseCfg.resolvedMinScoreThreshold(),
                req.adjacentWindow() != null ? req.adjacentWindow() : baseCfg.resolvedAdjacentWindow(),
                req.enableRerank() != null ? req.enableRerank() : baseCfg.rerankEnabled(),
                topK,
                req.rerankTopN() != null ? req.rerankTopN() : baseCfg.rerankTopN(),
                req.maxChunksPerDoc() != null ? req.maxChunksPerDoc() : baseCfg.maxChunksPerDoc()
        );
        int traceTopN = req.traceTopN() != null && req.traceTopN() > 0
                ? Math.max(RagEvalConstants.MIN_TRACE_TOP_N, Math.min(req.traceTopN(), RagEvalConstants.MAX_TRACE_TOP_N))
                : RagEvalConstants.DEFAULT_TRACE_TOP_N;

        Map<String, Object> configSnapshot = new LinkedHashMap<>();
        configSnapshot.put("kbId", kb.getId());
        configSnapshot.put("kbName", kb.getName());
        configSnapshot.put("embeddingModelId", kb.getEmbeddingModelId());
        configSnapshot.put("rerankModelId", kb.getRerankModelId());
        configSnapshot.put("chunkStrategy", kb.getChunkStrategy());
        configSnapshot.put("chunkSize", kb.getChunkSize());
        configSnapshot.put("chunkOverlap", kb.getChunkOverlap());
        configSnapshot.put("topK", topK);
        configSnapshot.put("traceTopN", traceTopN);
        configSnapshot.put("rerankTopN", effectiveCfg.resolvedRerankTopN(topK));
        configSnapshot.put("maxChunksPerDoc", effectiveCfg.resolvedMaxChunksPerDoc());
        configSnapshot.put("enableRerank", effectiveCfg.rerankEnabled());
        configSnapshot.put("vectorWeight", effectiveCfg.resolvedVectorWeight());
        configSnapshot.put("keywordWeight", effectiveCfg.resolvedKeywordWeight());
        configSnapshot.put("minScoreThreshold", effectiveCfg.resolvedMinScoreThreshold());
        configSnapshot.put("adjacentWindow", effectiveCfg.resolvedAdjacentWindow());

        OffsetDateTime now = OffsetDateTime.now();
        String runName = viewAndLookup.hasText(req.runName())
                ? req.runName().trim()
                : dataset.getName() + "-" + now.format(RUN_TIME_FMT);

        RagEvalRunEntity run = new RagEvalRunEntity();
        run.setId(UuidV7Util.nextId());
        run.setTenantId(user.tenantId());
        run.setOrgId(viewAndLookup.parseUuidOrNull(user.activeOrgId()));
        run.setUserId(user.userId());
        run.setDatasetId(dataset.getId());
        run.setKbId(kb.getId());
        run.setRunName(runName);
        run.setStatus(EvalRunStatus.PENDING.name());
        run.setTotalCount(queries.size());
        run.setCompletedCount(0);
        run.setTraceTopN(traceTopN);
        run.setConfigSnapshot(viewAndLookup.toJson(configSnapshot));
        run.setSummaryMetrics("{}");
        run.setErrorMessage("");
        runMapper.insert(run);

        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        cancelFlags.put(run.getId(), cancelFlag);
        RunExecutionContext execCtx = new RunExecutionContext(
                run.getId(), user, kb, queries, effectiveCfg, topK, traceTopN, cancelFlag
        );
        Runnable asyncTask = UserContextHolder.wrap(() -> executeRunAsync(execCtx));
        // 延迟至事务提交后再启动后台评测任务，避免后台线程读到尚未提交的实验记录
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evalExecutor.execute(asyncTask);
                }
            });
        } else {
            evalExecutor.execute(asyncTask);
        }
        return viewAndLookup.toRunView(run, dataset.getName(), kb.getName());
    }

    /**
     * 人工复核并修正单条评测明细的归因、候选相关度标注，并按需同步至评测集且重算整轮汇总指标。
     *
     * @param resultId 评测明细 ID
     * @param req      人工复核请求
     * @return 更新后的评测明细详情视图（附带刷新后的汇总指标与同步标记）
     */
    Map<String, Object> reviewResult(UUID resultId, RagEvalRequests.ReviewEvalResultRequest req) {
        UserContext user = viewAndLookup.requireUser();
        if (req == null) {
            // 复核请求体不能为空
            throw BusinessException.of(RetrievalErrorCode.EVAL_REVIEW_REQUEST_REQUIRED);
        }
        RagEvalResultEntity result = viewAndLookup.requireResult(user.tenantId(), resultId);
        List<CandidateTrace> candidates = viewAndLookup.parseCandidateTraces(result.getTopCandidates());
        List<GoldDocTrace> goldTraces = viewAndLookup.parseGoldTraces(result.getGoldTrace());
        List<String> goldDocIds = viewAndLookup.parseStringList(result.getGoldDocIds());
        List<String> goldDocNames = viewAndLookup.parseStringList(result.getGoldDocNames());

        Map<String, Integer> updateMap = new HashMap<>();
        if (req.candidateUpdates() != null) {
            for (RagEvalRequests.CandidateLabelUpdate u : req.candidateUpdates()) {
                if (u != null && viewAndLookup.hasText(u.chunkId())) {
                    updateMap.put(u.chunkId(), u.humanRelevanceLabel());
                }
            }
        }

        List<CandidateTrace> updatedCandidates = new ArrayList<>(candidates.size());
        Set<String> syncedDocIds = new LinkedHashSet<>(goldDocIds);
        Set<String> syncedDocNames = new LinkedHashSet<>(goldDocNames);
        RagEvalQueryEntity existingQuery = queryMapper.selectById(result.getQueryId());
        Set<String> syncedChunkIds = new LinkedHashSet<>(
                existingQuery != null ? viewAndLookup.parseStringList(existingQuery.getGoldChunkIds()) : List.of()
        );
        boolean syncDataset = Boolean.TRUE.equals(req.syncToDataset()) && !Boolean.TRUE.equals(result.getOod());

        for (CandidateTrace c : candidates) {
            CandidateTrace next = c;
            if (updateMap.containsKey(c.chunkId())) {
                Integer newLabel = updateMap.get(c.chunkId());
                next = c.withHumanRelevanceLabel(newLabel);
                if (syncDataset) {
                    applySyncDelta(syncedDocIds, syncedDocNames, syncedChunkIds, next);
                }
            }
            updatedCandidates.add(next);
        }

        if (syncDataset && !updateMap.isEmpty()) {
            queryMapper.update(new LambdaUpdateWrapper<RagEvalQueryEntity>()
                    .eq(RagEvalQueryEntity::getId, result.getQueryId())
                    .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                    .set(RagEvalQueryEntity::getGoldDocIds, viewAndLookup.toJson(new ArrayList<>(syncedDocIds)), JSONB_MAPPING)
                    .set(RagEvalQueryEntity::getGoldDocNames, viewAndLookup.toJson(new ArrayList<>(syncedDocNames)), JSONB_MAPPING)
                    .set(RagEvalQueryEntity::getGoldChunkIds, viewAndLookup.toJson(new ArrayList<>(syncedChunkIds)), JSONB_MAPPING)
                    .set(RagEvalQueryEntity::getUpdatedAt, OffsetDateTime.now()));
        }

        RagEvalAnalyzer.QueryGoldSpec spec = new RagEvalAnalyzer.QueryGoldSpec(
                Boolean.TRUE.equals(result.getOod()), goldDocIds, goldDocNames, List.of()
        );
        RagEvalAnalyzer.QueryEvalOutcome recomputed = analyzer.recomputeFromCandidates(spec, updatedCandidates, goldTraces);

        String humanErrorType = viewAndLookup.hasText(req.humanErrorType())
                ? viewAndLookup.validateErrorType(req.humanErrorType())
                : null;
        String humanNote = req.humanNote() != null ? req.humanNote().trim() : "";
        boolean reviewed = req.reviewed() == null || req.reviewed();
        OffsetDateTime now = OffsetDateTime.now();

        resultMapper.update(new LambdaUpdateWrapper<RagEvalResultEntity>()
                .eq(RagEvalResultEntity::getId, result.getId())
                .eq(RagEvalResultEntity::getTenantId, user.tenantId())
                .set(RagEvalResultEntity::getHitAt1, recomputed.hitAt1())
                .set(RagEvalResultEntity::getHitAt5, recomputed.hitAt5())
                .set(RagEvalResultEntity::getRecallAt10, recomputed.recallAt10())
                .set(RagEvalResultEntity::getMrrAt10, recomputed.mrrAt10())
                .set(RagEvalResultEntity::getNdcgAt10, recomputed.ndcgAt10())
                .set(RagEvalResultEntity::getOodRejected, recomputed.oodRejected())
                .set(RagEvalResultEntity::getAutoErrorType, recomputed.autoErrorType().name())
                .set(RagEvalResultEntity::getHumanErrorType, humanErrorType)
                .set(RagEvalResultEntity::getHumanNote, humanNote)
                .set(RagEvalResultEntity::getReviewed, reviewed)
                .set(RagEvalResultEntity::getTopCandidates, viewAndLookup.toJson(updatedCandidates), JSONB_MAPPING)
                .set(RagEvalResultEntity::getUpdatedAt, now));

        // 实时重算整轮汇总指标
        Map<String, Object> refreshedSummary = recalculateAndSaveRunSummary(user.tenantId(), result.getRunId());
        RagEvalResultEntity refreshedResult = viewAndLookup.requireResult(user.tenantId(), result.getId());
        Map<String, Object> detail = viewAndLookup.toResultDetailView(refreshedResult);
        detail.put("runSummaryMetrics", refreshedSummary);
        detail.put("syncedToDataset", syncDataset && !updateMap.isEmpty());
        return detail;
    }

    /**
     * 对比两轮评测实验的汇总指标与逐题变化明细。
     *
     * @param baseRunId   基线实验 ID
     * @param targetRunId 目标实验 ID
     * @return 实验对比结果 Map
     */
    Map<String, Object> diffRuns(UUID baseRunId, UUID targetRunId) {
        UserContext user = viewAndLookup.requireUser();
        RagEvalRunEntity baseRun = viewAndLookup.requireRun(user.tenantId(), baseRunId);
        RagEvalRunEntity targetRun = viewAndLookup.requireRun(user.tenantId(), targetRunId);

        List<RagEvalResultEntity> baseResults = loadRunResultsForSummary(user.tenantId(), baseRun.getId());
        List<RagEvalResultEntity> targetResults = loadRunResultsForSummary(user.tenantId(), targetRun.getId());
        Map<String, Object> diff = analyzer.diffRuns(baseResults, targetResults);
        diff.put("baseRunName", baseRun.getRunName());
        diff.put("targetRunName", targetRun.getRunName());
        return diff;
    }

    /**
     * 将指定评测实验的全部明细导出为 JSONL 字符串。
     *
     * @param runId 评测实验 ID
     * @return JSONL 格式的评测明细文本
     */
    String exportRunJsonl(UUID runId) {
        UserContext user = viewAndLookup.requireUser();
        viewAndLookup.requireRun(user.tenantId(), runId);
        List<RagEvalResultEntity> results = resultMapper.selectList(new LambdaQueryWrapper<RagEvalResultEntity>()
                .eq(RagEvalResultEntity::getTenantId, user.tenantId())
                .eq(RagEvalResultEntity::getRunId, runId)
                .orderByAsc(RagEvalResultEntity::getCreatedAt));
        StringBuilder sb = new StringBuilder(results.size() * 1024);
        for (RagEvalResultEntity r : results) {
            sb.append(viewAndLookup.toJson(viewAndLookup.toResultDetailView(r))).append('\n');
        }
        return sb.toString();
    }

    /**
     * 后台虚拟线程受控并发执行整轮评测。
     *
     * @param ctx 异步评测任务执行上下文
     */
    void executeRunAsync(RunExecutionContext ctx) {
        UUID runId = ctx.runId();
        String tenantId = ctx.user().tenantId();
        int started = runMapper.update(new LambdaUpdateWrapper<RagEvalRunEntity>()
                .eq(RagEvalRunEntity::getId, runId)
                .eq(RagEvalRunEntity::getTenantId, tenantId)
                .eq(RagEvalRunEntity::getStatus, EvalRunStatus.PENDING.name())
                .set(RagEvalRunEntity::getStatus, EvalRunStatus.RUNNING.name())
                .set(RagEvalRunEntity::getStartedAt, OffsetDateTime.now())
                .set(RagEvalRunEntity::getUpdatedAt, OffsetDateTime.now()));
        if (started == 0) {
            cancelFlags.remove(runId);
            return;
        }

        Semaphore semaphore = new Semaphore(RagEvalConstants.EVAL_CONCURRENCY);
        AtomicInteger completed = new AtomicInteger(0);
        Map<UUID, KnowledgeBaseEntity> kbMap = Collections.singletonMap(ctx.kb().getId(), ctx.kb());
        int rerankPool = ctx.retrievalConfig().resolvedRerankTopN(ctx.topK());
        int candidateLimit = Math.max(RagEvalConstants.MIN_EVAL_CANDIDATE_LIMIT,
                Math.max(rerankPool, Math.max(ctx.topK() * 3, ctx.traceTopN() * 2)));

        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>(ctx.queries().size());
            for (RagEvalQueryEntity q : ctx.queries()) {
                if (!isRunStillRunning(tenantId, runId, ctx.cancelFlag())) {
                    break;
                }
                futures.add(CompletableFuture.runAsync(UserContextHolder.wrap(() -> {
                    if (!isRunStillRunning(tenantId, runId, ctx.cancelFlag())) {
                        return;
                    }
                    try {
                        semaphore.acquire();
                        try {
                            if (!isRunStillRunning(tenantId, runId, ctx.cancelFlag())) {
                                return;
                            }
                            if (!evaluateSingleQuery(ctx, q, kbMap, candidateLimit)) {
                                return;
                            }
                            int done = completed.incrementAndGet();
                            if (done % RagEvalConstants.PROGRESS_FLUSH_STEP == 0 || done == ctx.queries().size()) {
                                runMapper.update(new LambdaUpdateWrapper<RagEvalRunEntity>()
                                        .eq(RagEvalRunEntity::getId, runId)
                                        .eq(RagEvalRunEntity::getTenantId, tenantId)
                                        .eq(RagEvalRunEntity::getStatus, EvalRunStatus.RUNNING.name())
                                        .set(RagEvalRunEntity::getCompletedCount, done)
                                        .set(RagEvalRunEntity::getUpdatedAt, OffsetDateTime.now()));
                            }
                        } finally {
                            semaphore.release();
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        log.warn("RAG 评测任务被中断: runId={}", runId);
                    }
                }), evalExecutor));
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

            RagEvalRunEntity latestRun = runMapper.selectById(runId);
            if (latestRun == null || !EvalRunStatus.RUNNING.name().equals(latestRun.getStatus())) {
                return;
            }
            Map<String, Object> summary = recalculateAndSaveRunSummary(tenantId, runId);
            String finalStatus = ctx.cancelFlag().get() ? EvalRunStatus.CANCELLED.name() : EvalRunStatus.COMPLETED.name();
            runMapper.update(new LambdaUpdateWrapper<RagEvalRunEntity>()
                    .eq(RagEvalRunEntity::getId, runId)
                    .eq(RagEvalRunEntity::getTenantId, tenantId)
                    .eq(RagEvalRunEntity::getStatus, EvalRunStatus.RUNNING.name())
                    .set(RagEvalRunEntity::getStatus, finalStatus)
                    .set(RagEvalRunEntity::getCompletedCount, completed.get())
                    .set(RagEvalRunEntity::getSummaryMetrics, viewAndLookup.toJson(summary), JSONB_MAPPING)
                    .set(RagEvalRunEntity::getFinishedAt, OffsetDateTime.now())
                    .set(RagEvalRunEntity::getUpdatedAt, OffsetDateTime.now()));
        } catch (Exception ex) {
            log.warn("RAG 评测实验执行失败: runId={}, reason={}", runId, ex.getMessage(), ex);
            runMapper.update(new LambdaUpdateWrapper<RagEvalRunEntity>()
                    .eq(RagEvalRunEntity::getId, runId)
                    .eq(RagEvalRunEntity::getTenantId, tenantId)
                    .eq(RagEvalRunEntity::getStatus, EvalRunStatus.RUNNING.name())
                    .set(RagEvalRunEntity::getStatus, EvalRunStatus.FAILED.name())
                    .set(RagEvalRunEntity::getCompletedCount, completed.get())
                    .set(RagEvalRunEntity::getErrorMessage, viewAndLookup.truncate(ex.getMessage(), 500))
                    .set(RagEvalRunEntity::getFinishedAt, OffsetDateTime.now())
                    .set(RagEvalRunEntity::getUpdatedAt, OffsetDateTime.now()));
        } finally {
            cancelFlags.remove(runId);
        }
    }

    /**
     * 校验实验在本地标记与数据库权威状态上均仍处于 RUNNING，支持跨实例取消与并发删除感知。
     *
     * @param tenantId   租户 ID
     * @param runId      评测实验 ID
     * @param cancelFlag 本地取消标记
     * @return 实验仍处于运行中返回 {@code true}，否则返回 {@code false}
     */
    private boolean isRunStillRunning(String tenantId, UUID runId, AtomicBoolean cancelFlag) {
        if (cancelFlag.get()) {
            return false;
        }
        RagEvalRunEntity current = runMapper.selectOne(new LambdaQueryWrapper<RagEvalRunEntity>()
                .select(RagEvalRunEntity::getId, RagEvalRunEntity::getStatus)
                .eq(RagEvalRunEntity::getId, runId)
                .eq(RagEvalRunEntity::getTenantId, tenantId));
        if (current == null || !EvalRunStatus.RUNNING.name().equals(current.getStatus())) {
            cancelFlag.set(true);
            return false;
        }
        return true;
    }

    /**
     * 执行单条 Query 的全链路采样检索、指标计算与结果落库；若实验已取消或删除则跳过/清理不留孤立数据。
     *
     * @param ctx            异步评测任务执行上下文
     * @param q              待评测的问句实体
     * @param kbMap          关联知识库实体映射
     * @param candidateLimit 单路召回候选上限
     * @return 成功落库返回 {@code true}，实验已中止返回 {@code false}
     */
    private boolean evaluateSingleQuery(RunExecutionContext ctx,
                                        RagEvalQueryEntity q,
                                        Map<UUID, KnowledgeBaseEntity> kbMap,
                                        int candidateLimit) {
        RetrievalContext retrievalCtx = new RetrievalContext(
                ctx.user(),
                q.getQueryText(),
                List.of(ctx.kb().getId()),
                List.of(),
                null,
                Map.of(),
                kbMap,
                ctx.retrievalConfig(),
                ctx.topK(),
                candidateLimit,
                ctx.retrievalConfig().rerankEnabled(),
                null,
                ctx.kb().getRerankModelId()
        );
        RetrievalPipeline.TraceRetrievalResult trace = retrievalPipeline.executeWithTrace(retrievalCtx, ctx.traceTopN());

        RagEvalAnalyzer.QueryGoldSpec spec = new RagEvalAnalyzer.QueryGoldSpec(
                Boolean.TRUE.equals(q.getOod()),
                viewAndLookup.parseStringList(q.getGoldDocIds()),
                viewAndLookup.parseStringList(q.getGoldDocNames()),
                viewAndLookup.parseStringList(q.getGoldChunkIds())
        );
        RagEvalAnalyzer.QueryEvalOutcome outcome = analyzer.evaluate(spec, trace);

        RagEvalResultEntity entity = new RagEvalResultEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(ctx.user().tenantId());
        entity.setRunId(ctx.runId());
        entity.setDatasetId(q.getDatasetId());
        entity.setQueryId(q.getId());
        entity.setQueryText(q.getQueryText());
        entity.setOod(Boolean.TRUE.equals(q.getOod()));
        entity.setGoldDocIds(q.getGoldDocIds() != null ? q.getGoldDocIds() : "[]");
        entity.setGoldDocNames(q.getGoldDocNames() != null ? q.getGoldDocNames() : "[]");
        entity.setHitAt1(outcome.hitAt1());
        entity.setHitAt5(outcome.hitAt5());
        entity.setRecallAt10(outcome.recallAt10());
        entity.setMrrAt10(outcome.mrrAt10());
        entity.setNdcgAt10(outcome.ndcgAt10());
        entity.setOodRejected(outcome.oodRejected());
        Object totalMs = trace.metrics().get("totalMs");
        entity.setLatencyMs(totalMs instanceof Number n ? n.longValue() : 0L);
        entity.setAutoErrorType(outcome.autoErrorType().name());
        entity.setHumanErrorType(null);
        entity.setHumanNote("");
        entity.setReviewed(false);
        entity.setRouteMetrics(viewAndLookup.toJson(trace.metrics()));
        entity.setGoldTrace(viewAndLookup.toJson(outcome.goldTraces()));
        entity.setTopCandidates(viewAndLookup.toJson(outcome.labeledCandidates()));
        return persistEvalResultAtomically(ctx, entity);
    }

    /**
     * 在持有实验行排他锁的短事务内原子落库单条评测明细，防止实验已被删除或取消后残留孤立明细。
     *
     * @param ctx    评测运行上下文
     * @param entity 待落库的评测明细实体
     * @return 是否落库成功（实验已中止时返回 {@code false}）
     */
    private boolean persistEvalResultAtomically(RunExecutionContext ctx, RagEvalResultEntity entity) {
        TransactionTemplate transactionTemplate = transactionTemplateSupplier.get();
        if (transactionTemplate != null) {
            Boolean saved = transactionTemplate.execute(status -> {
                runMapper.lockRunExclusive(ctx.runId());
                if (!isRunStillRunning(ctx.user().tenantId(), ctx.runId(), ctx.cancelFlag())) {
                    return false;
                }
                resultMapper.insert(entity);
                return true;
            });
            return Boolean.TRUE.equals(saved);
        }
        if (!isRunStillRunning(ctx.user().tenantId(), ctx.runId(), ctx.cancelFlag())) {
            return false;
        }
        resultMapper.insert(entity);
        if (runMapper.selectById(ctx.runId()) == null) {
            resultMapper.deleteById(entity.getId());
            ctx.cancelFlag().set(true);
            return false;
        }
        return true;
    }

    /**
     * 重算并持久化整轮实验的汇总指标与错因分布。
     *
     * @param tenantId 租户 ID
     * @param runId    评测实验 ID
     * @return 重算后的汇总指标映射
     */
    private Map<String, Object> recalculateAndSaveRunSummary(String tenantId, UUID runId) {
        List<RagEvalResultEntity> results = loadRunResultsForSummary(tenantId, runId);
        Map<String, Object> summary = analyzer.summarizeRun(results);
        runMapper.update(new LambdaUpdateWrapper<RagEvalRunEntity>()
                .eq(RagEvalRunEntity::getId, runId)
                .eq(RagEvalRunEntity::getTenantId, tenantId)
                .set(RagEvalRunEntity::getSummaryMetrics, viewAndLookup.toJson(summary), JSONB_MAPPING)
                .set(RagEvalRunEntity::getUpdatedAt, OffsetDateTime.now()));
        return summary;
    }

    /**
     * 仅查询汇总与 Diff 所需的轻量字段，避免加载大体积 Top-20 JSON。
     *
     * @param tenantId 租户 ID
     * @param runId    评测实验 ID
     * @return 轻量字段的评测明细实体列表
     */
    private List<RagEvalResultEntity> loadRunResultsForSummary(String tenantId, UUID runId) {
        return resultMapper.selectList(new LambdaQueryWrapper<RagEvalResultEntity>()
                .select(
                        RagEvalResultEntity::getId,
                        RagEvalResultEntity::getQueryId,
                        RagEvalResultEntity::getQueryText,
                        RagEvalResultEntity::getOod,
                        RagEvalResultEntity::getHitAt1,
                        RagEvalResultEntity::getHitAt5,
                        RagEvalResultEntity::getRecallAt10,
                        RagEvalResultEntity::getMrrAt10,
                        RagEvalResultEntity::getNdcgAt10,
                        RagEvalResultEntity::getOodRejected,
                        RagEvalResultEntity::getLatencyMs,
                        RagEvalResultEntity::getAutoErrorType,
                        RagEvalResultEntity::getHumanErrorType,
                        RagEvalResultEntity::getReviewed
                )
                .eq(RagEvalResultEntity::getTenantId, tenantId)
                .eq(RagEvalResultEntity::getRunId, runId));
    }

    /**
     * 将人工改标结果同步至评测集正例文档 ID、名称与切片 ID 集合。
     *
     * @param docIds   待更新的正例文档 ID 集合
     * @param docNames 待更新的正例文档名集合
     * @param chunkIds 待更新的正例切片 ID 集合
     * @param c        已应用人工标签的候选追踪记录
     */
    private void applySyncDelta(Set<String> docIds, Set<String> docNames, Set<String> chunkIds, CandidateTrace c) {
        if (c.effectiveRelevance() == RagEvalConstants.RELEVANCE_RELEVANT) {
            if (viewAndLookup.hasText(c.docId())) {
                docIds.add(c.docId());
            }
            if (viewAndLookup.hasText(c.docName())) {
                docNames.add(c.docName());
            }
            if (viewAndLookup.hasText(c.chunkId())) {
                chunkIds.add(c.chunkId());
            }
        } else if (c.relevanceLabel() == RagEvalConstants.RELEVANCE_RELEVANT) {
            if (viewAndLookup.hasText(c.docId())) {
                docIds.remove(c.docId());
            }
            if (viewAndLookup.hasText(c.docName())) {
                docNames.remove(c.docName());
            }
            if (viewAndLookup.hasText(c.chunkId())) {
                chunkIds.remove(c.chunkId());
            }
        }
    }
}
