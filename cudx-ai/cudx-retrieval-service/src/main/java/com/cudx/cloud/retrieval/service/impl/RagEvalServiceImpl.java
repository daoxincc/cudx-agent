package com.cudx.cloud.retrieval.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.retrieval.constant.RagEvalConstants;
import com.cudx.cloud.retrieval.dto.EvalDatasetPageQuery;
import com.cudx.cloud.retrieval.dto.EvalQueryPageQuery;
import com.cudx.cloud.retrieval.dto.EvalResultPageQuery;
import com.cudx.cloud.retrieval.dto.EvalRunPageQuery;
import com.cudx.cloud.retrieval.dto.RagEvalRequests;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.entity.RagEvalDatasetEntity;
import com.cudx.cloud.retrieval.entity.RagEvalQueryEntity;
import com.cudx.cloud.retrieval.entity.RagEvalResultEntity;
import com.cudx.cloud.retrieval.entity.RagEvalRunEntity;
import com.cudx.cloud.retrieval.enums.EvalErrorType;
import com.cudx.cloud.retrieval.enums.EvalRunStatus;
import com.cudx.cloud.retrieval.enums.RetrievalErrorCode;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalDatasetMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalQueryMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalResultMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalRunMapper;
import com.cudx.cloud.retrieval.model.CandidateTrace;
import com.cudx.cloud.retrieval.model.GoldDocTrace;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.pipeline.RetrievalPipeline;
import com.cudx.cloud.retrieval.service.RagEvalAnalyzer;
import com.cudx.cloud.retrieval.service.RagEvalService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * RAG 检索评测集、异步评测实验执行与 Top-20 候选错误归因服务实现。
 */
@Slf4j
@Service
public class RagEvalServiceImpl implements RagEvalService {

    private static final DateTimeFormatter RUN_TIME_FMT = DateTimeFormatter.ofPattern("MMdd-HHmm");
    private static final String JSONB_MAPPING = "typeHandler=com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler";

    private final ExecutorService evalExecutor = UserContextHolder.wrapExecutor(
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("cudx-rag-eval-", 0).factory())
    );
    private final Map<UUID, AtomicBoolean> cancelFlags = new ConcurrentHashMap<>();

    private final RagEvalDatasetMapper datasetMapper;
    private final RagEvalQueryMapper queryMapper;
    private final RagEvalRunMapper runMapper;
    private final RagEvalResultMapper resultMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final RetrievalPipeline retrievalPipeline;
    private final RagEvalAnalyzer analyzer;
    private final ObjectMapper objectMapper;
    private TransactionTemplate transactionTemplate;

    /** 注入编程式事务模板（可选，兼容轻量单元测试）。 */
    @Autowired(required = false)
    public void setTransactionTemplate(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 构造 RAG 检索评测与归因服务。
     */
    public RagEvalServiceImpl(RagEvalDatasetMapper datasetMapper,
                              RagEvalQueryMapper queryMapper,
                              RagEvalRunMapper runMapper,
                              RagEvalResultMapper resultMapper,
                              KnowledgeBaseMapper kbMapper,
                              RetrievalPipeline retrievalPipeline,
                              RagEvalAnalyzer analyzer,
                              ObjectMapper objectMapper) {
        this.datasetMapper = datasetMapper;
        this.queryMapper = queryMapper;
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.kbMapper = kbMapper;
        this.retrievalPipeline = retrievalPipeline;
        this.analyzer = analyzer;
        this.objectMapper = objectMapper;
    }

    /** 容器销毁时优雅关闭评测虚拟线程执行器。 */
    @PreDestroy
    public void shutdown() {
        cancelFlags.values().forEach(flag -> flag.set(true));
        evalExecutor.shutdown();
    }

    @Override
    public PageResult<Map<String, Object>> pageDatasets(EvalDatasetPageQuery query) {
        UserContext user = requireUser();
        LambdaQueryWrapper<RagEvalDatasetEntity> wrapper = new LambdaQueryWrapper<RagEvalDatasetEntity>()
                .eq(RagEvalDatasetEntity::getTenantId, user.tenantId())
                .eq(query.getKbId() != null, RagEvalDatasetEntity::getKbId, query.getKbId())
                .like(hasText(query.getKeyword()), RagEvalDatasetEntity::getName, query.getKeyword())
                .orderByDesc(RagEvalDatasetEntity::getUpdatedAt);
        DataScopeHelper.apply(wrapper, user, RagEvalDatasetEntity::getOrgId, RagEvalDatasetEntity::getUserId);

        Page<RagEvalDatasetEntity> page = datasetMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
        Map<UUID, String> kbNames = loadKbNames(user.tenantId(), page.getRecords().stream().map(RagEvalDatasetEntity::getKbId).toList());
        List<Map<String, Object>> rows = page.getRecords().stream()
                .map(d -> toDatasetView(d, kbNames.get(d.getKbId())))
                .toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("创建检索评测集")
    public Map<String, Object> createDataset(RagEvalRequests.SaveDatasetRequest req) {
        UserContext user = requireUser();
        if (req == null || req.kbId() == null || !hasText(req.name())) {
            // 评测集名称与关联知识库不能为空
            throw BusinessException.of(RetrievalErrorCode.EVAL_DATASET_NAME_AND_KB_REQUIRED);
        }
        KnowledgeBaseEntity kb = requireKb(user.tenantId(), req.kbId());

        OffsetDateTime now = OffsetDateTime.now();
        RagEvalDatasetEntity entity = new RagEvalDatasetEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(user.tenantId());
        entity.setOrgId(parseUuidOrNull(user.activeOrgId()));
        entity.setUserId(user.userId());
        entity.setKbId(kb.getId());
        entity.setName(req.name().trim());
        entity.setDescription(req.description() != null ? req.description().trim() : "");
        entity.setQueryCount(0);
        entity.setOodCount(0);
        datasetMapper.insert(entity);
        return toDatasetView(entity, kb.getName());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除检索评测集", snapshot = true)
    public void deleteDataset(UUID datasetId) {
        UserContext user = requireUser();
        // 先获取评测集排他锁（阻止并发 startRun），再按有序 runId 获取实验排他锁（阻止并发结果写入）
        runMapper.lockDatasetExclusive(datasetId);
        RagEvalDatasetEntity dataset = requireDataset(user.tenantId(), datasetId);
        List<RagEvalRunEntity> runs = runMapper.selectList(new LambdaQueryWrapper<RagEvalRunEntity>()
                .select(RagEvalRunEntity::getId)
                .eq(RagEvalRunEntity::getTenantId, user.tenantId())
                .eq(RagEvalRunEntity::getDatasetId, dataset.getId())
                .orderByAsc(RagEvalRunEntity::getId));
        for (RagEvalRunEntity r : runs) {
            runMapper.lockRunExclusive(r.getId());
            AtomicBoolean flag = cancelFlags.get(r.getId());
            if (flag != null) {
                flag.set(true);
            }
        }
        resultMapper.delete(new LambdaQueryWrapper<RagEvalResultEntity>()
                .eq(RagEvalResultEntity::getTenantId, user.tenantId())
                .eq(RagEvalResultEntity::getDatasetId, dataset.getId()));
        runMapper.delete(new LambdaQueryWrapper<RagEvalRunEntity>()
                .eq(RagEvalRunEntity::getTenantId, user.tenantId())
                .eq(RagEvalRunEntity::getDatasetId, dataset.getId()));
        queryMapper.delete(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                .eq(RagEvalQueryEntity::getDatasetId, dataset.getId()));
        datasetMapper.deleteById(dataset.getId());
    }

    @Override
    public PageResult<Map<String, Object>> pageQueries(UUID datasetId, EvalQueryPageQuery query) {
        UserContext user = requireUser();
        requireDataset(user.tenantId(), datasetId);

        LambdaQueryWrapper<RagEvalQueryEntity> wrapper = new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                .eq(RagEvalQueryEntity::getDatasetId, datasetId)
                .eq(query.getOod() != null, RagEvalQueryEntity::getOod, query.getOod())
                .like(hasText(query.getKeyword()), RagEvalQueryEntity::getQueryText, query.getKeyword())
                .orderByAsc(RagEvalQueryEntity::getCreatedAt);

        Page<RagEvalQueryEntity> page = queryMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
        List<Map<String, Object>> rows = page.getRecords().stream().map(this::toQueryView).toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("批量导入检索评测集 Query")
    public Map<String, Object> importQueries(UUID datasetId, RagEvalRequests.ImportQueriesRequest req) {
        UserContext user = requireUser();
        RagEvalDatasetEntity dataset = requireDataset(user.tenantId(), datasetId);
        if (req == null || req.items() == null || req.items().isEmpty()) {
            // 导入列表不能为空
            throw BusinessException.of(RetrievalErrorCode.EVAL_IMPORT_ITEMS_REQUIRED);
        }
        if (Boolean.TRUE.equals(req.replaceExisting())) {
            queryMapper.delete(new LambdaQueryWrapper<RagEvalQueryEntity>()
                    .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                    .eq(RagEvalQueryEntity::getDatasetId, dataset.getId()));
        }

        int imported = 0;
        OffsetDateTime now = OffsetDateTime.now();
        for (RagEvalRequests.ImportQueryItem item : req.items()) {
            if (item == null || !hasText(item.queryText())) {
                continue;
            }
            RagEvalQueryEntity entity = new RagEvalQueryEntity();
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(user.tenantId());
            entity.setDatasetId(dataset.getId());
            entity.setQueryText(item.queryText().trim());
            entity.setOod(Boolean.TRUE.equals(item.ood()));
            entity.setGoldDocIds(toJson(cleanList(item.goldDocIds())));
            entity.setGoldDocNames(toJson(cleanList(item.goldDocNames())));
            entity.setGoldChunkIds(toJson(cleanList(item.goldChunkIds())));
            entity.setTags(toJson(cleanList(item.tags())));
            entity.setRemark(item.remark() != null ? item.remark().trim() : "");
            queryMapper.insert(entity);
            imported++;
        }

        int[] counts = refreshDatasetCounts(user.tenantId(), dataset.getId());
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("datasetId", dataset.getId());
        resp.put("importedCount", imported);
        resp.put("queryCount", counts[0]);
        resp.put("oodCount", counts[1]);
        return resp;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteQuery(UUID datasetId, UUID queryId) {
        UserContext user = requireUser();
        requireDataset(user.tenantId(), datasetId);
        queryMapper.delete(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                .eq(RagEvalQueryEntity::getDatasetId, datasetId)
                .eq(RagEvalQueryEntity::getId, queryId));
        refreshDatasetCounts(user.tenantId(), datasetId);
    }

    @Override
    public PageResult<Map<String, Object>> pageRuns(EvalRunPageQuery query) {
        UserContext user = requireUser();
        LambdaQueryWrapper<RagEvalRunEntity> wrapper = new LambdaQueryWrapper<RagEvalRunEntity>()
                .eq(RagEvalRunEntity::getTenantId, user.tenantId())
                .eq(query.getDatasetId() != null, RagEvalRunEntity::getDatasetId, query.getDatasetId())
                .eq(query.getKbId() != null, RagEvalRunEntity::getKbId, query.getKbId())
                .eq(hasText(query.getStatus()), RagEvalRunEntity::getStatus, query.getStatus())
                .orderByDesc(RagEvalRunEntity::getCreatedAt);
        DataScopeHelper.apply(wrapper, user, RagEvalRunEntity::getOrgId, RagEvalRunEntity::getUserId);

        Page<RagEvalRunEntity> page = runMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
        Map<UUID, String> kbNames = loadKbNames(user.tenantId(), page.getRecords().stream().map(RagEvalRunEntity::getKbId).toList());
        Map<UUID, String> dsNames = loadDatasetNames(user.tenantId(), page.getRecords().stream().map(RagEvalRunEntity::getDatasetId).toList());
        List<Map<String, Object>> rows = page.getRecords().stream()
                .map(r -> toRunView(r, dsNames.get(r.getDatasetId()), kbNames.get(r.getKbId())))
                .toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public Map<String, Object> getRunDetail(UUID runId) {
        UserContext user = requireUser();
        RagEvalRunEntity run = requireRun(user.tenantId(), runId);
        Map<UUID, String> kbNames = loadKbNames(user.tenantId(), List.of(run.getKbId()));
        Map<UUID, String> dsNames = loadDatasetNames(user.tenantId(), List.of(run.getDatasetId()));
        return toRunView(run, dsNames.get(run.getDatasetId()), kbNames.get(run.getKbId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("发起 RAG 检索评测实验")
    public Map<String, Object> startRun(RagEvalRequests.StartEvalRunRequest req) {
        UserContext user = requireUser();
        if (req == null || req.datasetId() == null) {
            // 请选择评测集
            throw BusinessException.of(RetrievalErrorCode.EVAL_DATASET_REQUIRED);
        }
        // 获取评测集共享锁，与 deleteDataset 的排他锁互斥，防止删除期间创建孤立实验
        runMapper.lockDatasetShared(req.datasetId());
        RagEvalDatasetEntity dataset = requireDataset(user.tenantId(), req.datasetId());
        UUID targetKbId = req.kbId() != null ? req.kbId() : dataset.getKbId();
        KnowledgeBaseEntity kb = requireKb(user.tenantId(), targetKbId);

        List<RagEvalQueryEntity> queries = queryMapper.selectList(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                .eq(RagEvalQueryEntity::getDatasetId, dataset.getId())
                .orderByAsc(RagEvalQueryEntity::getCreatedAt));
        if (queries.isEmpty()) {
            // 当前评测集暂无 Query 条目，请先导入评测数据
            throw BusinessException.of(RetrievalErrorCode.EVAL_DATASET_NO_QUERIES);
        }

        KbRetrievalConfig baseCfg = parseRetrievalConfig(kb.getRetrievalConfig());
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
        String runName = hasText(req.runName())
                ? req.runName().trim()
                : dataset.getName() + "-" + now.format(RUN_TIME_FMT);

        RagEvalRunEntity run = new RagEvalRunEntity();
        run.setId(UuidV7Util.nextId());
        run.setTenantId(user.tenantId());
        run.setOrgId(parseUuidOrNull(user.activeOrgId()));
        run.setUserId(user.userId());
        run.setDatasetId(dataset.getId());
        run.setKbId(kb.getId());
        run.setRunName(runName);
        run.setStatus(EvalRunStatus.PENDING.name());
        run.setTotalCount(queries.size());
        run.setCompletedCount(0);
        run.setTraceTopN(traceTopN);
        run.setConfigSnapshot(toJson(configSnapshot));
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
        return toRunView(run, dataset.getName(), kb.getName());
    }

    @Override
    public Map<String, Object> cancelRun(UUID runId) {
        UserContext user = requireUser();
        RagEvalRunEntity run = requireRun(user.tenantId(), runId);
        AtomicBoolean flag = cancelFlags.get(runId);
        if (flag != null) {
            flag.set(true);
        }
        if (EvalRunStatus.PENDING.name().equals(run.getStatus()) || EvalRunStatus.RUNNING.name().equals(run.getStatus())) {
            runMapper.update(new LambdaUpdateWrapper<RagEvalRunEntity>()
                    .eq(RagEvalRunEntity::getId, runId)
                    .eq(RagEvalRunEntity::getTenantId, user.tenantId())
                    .in(RagEvalRunEntity::getStatus, List.of(EvalRunStatus.PENDING.name(), EvalRunStatus.RUNNING.name()))
                    .set(RagEvalRunEntity::getStatus, EvalRunStatus.CANCELLED.name())
                    .set(RagEvalRunEntity::getFinishedAt, OffsetDateTime.now())
                    .set(RagEvalRunEntity::getUpdatedAt, OffsetDateTime.now()));
        }
        return getRunDetail(runId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除检索评测实验", snapshot = true)
    public void deleteRun(UUID runId) {
        UserContext user = requireUser();
        // 获取实验级排他锁，与后台结果写入短事务严格串行，消除孤立结果窗口
        runMapper.lockRunExclusive(runId);
        RagEvalRunEntity run = requireRun(user.tenantId(), runId);
        AtomicBoolean flag = cancelFlags.remove(run.getId());
        if (flag != null) {
            flag.set(true);
        }
        resultMapper.delete(new LambdaQueryWrapper<RagEvalResultEntity>()
                .eq(RagEvalResultEntity::getTenantId, user.tenantId())
                .eq(RagEvalResultEntity::getRunId, run.getId()));
        runMapper.deleteById(run.getId());
    }

    @Override
    public PageResult<Map<String, Object>> pageResults(UUID runId, EvalResultPageQuery query) {
        UserContext user = requireUser();
        requireRun(user.tenantId(), runId);

        LambdaQueryWrapper<RagEvalResultEntity> wrapper = new LambdaQueryWrapper<RagEvalResultEntity>()
                .select(
                        RagEvalResultEntity::getId,
                        RagEvalResultEntity::getRunId,
                        RagEvalResultEntity::getQueryId,
                        RagEvalResultEntity::getQueryText,
                        RagEvalResultEntity::getOod,
                        RagEvalResultEntity::getGoldDocIds,
                        RagEvalResultEntity::getGoldDocNames,
                        RagEvalResultEntity::getHitAt1,
                        RagEvalResultEntity::getHitAt5,
                        RagEvalResultEntity::getRecallAt10,
                        RagEvalResultEntity::getMrrAt10,
                        RagEvalResultEntity::getNdcgAt10,
                        RagEvalResultEntity::getOodRejected,
                        RagEvalResultEntity::getLatencyMs,
                        RagEvalResultEntity::getAutoErrorType,
                        RagEvalResultEntity::getHumanErrorType,
                        RagEvalResultEntity::getHumanNote,
                        RagEvalResultEntity::getReviewed,
                        RagEvalResultEntity::getUpdatedAt
                )
                .eq(RagEvalResultEntity::getTenantId, user.tenantId())
                .eq(RagEvalResultEntity::getRunId, runId)
                .eq(query.getOod() != null, RagEvalResultEntity::getOod, query.getOod())
                .eq(query.getReviewed() != null, RagEvalResultEntity::getReviewed, query.getReviewed())
                .like(hasText(query.getKeyword()), RagEvalResultEntity::getQueryText, query.getKeyword())
                .orderByAsc(RagEvalResultEntity::getCreatedAt);

        if (hasText(query.getErrorType())) {
            String err = query.getErrorType().trim();
            wrapper.and(w -> w.eq(RagEvalResultEntity::getHumanErrorType, err)
                    .or(inner -> inner.isNull(RagEvalResultEntity::getHumanErrorType)
                            .eq(RagEvalResultEntity::getAutoErrorType, err)));
        }

        Page<RagEvalResultEntity> page = resultMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
        List<Map<String, Object>> rows = page.getRecords().stream().map(this::toResultSummaryView).toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public Map<String, Object> getResultDetail(UUID resultId) {
        UserContext user = requireUser();
        RagEvalResultEntity result = requireResult(user.tenantId(), resultId);
        return toResultDetailView(result);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("人工复核并修正检索评测归因与标注")
    public Map<String, Object> reviewResult(UUID resultId, RagEvalRequests.ReviewEvalResultRequest req) {
        UserContext user = requireUser();
        if (req == null) {
            // 复核请求体不能为空
            throw BusinessException.of(RetrievalErrorCode.EVAL_REVIEW_REQUEST_REQUIRED);
        }
        RagEvalResultEntity result = requireResult(user.tenantId(), resultId);
        List<CandidateTrace> candidates = parseCandidateTraces(result.getTopCandidates());
        List<GoldDocTrace> goldTraces = parseGoldTraces(result.getGoldTrace());
        List<String> goldDocIds = parseStringList(result.getGoldDocIds());
        List<String> goldDocNames = parseStringList(result.getGoldDocNames());

        Map<String, Integer> updateMap = new HashMap<>();
        if (req.candidateUpdates() != null) {
            for (RagEvalRequests.CandidateLabelUpdate u : req.candidateUpdates()) {
                if (u != null && hasText(u.chunkId())) {
                    updateMap.put(u.chunkId(), u.humanRelevanceLabel());
                }
            }
        }

        List<CandidateTrace> updatedCandidates = new ArrayList<>(candidates.size());
        Set<String> syncedDocIds = new LinkedHashSet<>(goldDocIds);
        Set<String> syncedDocNames = new LinkedHashSet<>(goldDocNames);
        RagEvalQueryEntity existingQuery = queryMapper.selectById(result.getQueryId());
        Set<String> syncedChunkIds = new LinkedHashSet<>(
                existingQuery != null ? parseStringList(existingQuery.getGoldChunkIds()) : List.of()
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
                    .set(RagEvalQueryEntity::getGoldDocIds, toJson(new ArrayList<>(syncedDocIds)), JSONB_MAPPING)
                    .set(RagEvalQueryEntity::getGoldDocNames, toJson(new ArrayList<>(syncedDocNames)), JSONB_MAPPING)
                    .set(RagEvalQueryEntity::getGoldChunkIds, toJson(new ArrayList<>(syncedChunkIds)), JSONB_MAPPING)
                    .set(RagEvalQueryEntity::getUpdatedAt, OffsetDateTime.now()));
        }

        RagEvalAnalyzer.QueryGoldSpec spec = new RagEvalAnalyzer.QueryGoldSpec(
                Boolean.TRUE.equals(result.getOod()), goldDocIds, goldDocNames, List.of()
        );
        RagEvalAnalyzer.QueryEvalOutcome recomputed = analyzer.recomputeFromCandidates(spec, updatedCandidates, goldTraces);

        String humanErrorType = hasText(req.humanErrorType()) ? validateErrorType(req.humanErrorType()) : null;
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
                .set(RagEvalResultEntity::getTopCandidates, toJson(updatedCandidates), JSONB_MAPPING)
                .set(RagEvalResultEntity::getUpdatedAt, now));

        // 实时重算整轮汇总指标
        Map<String, Object> refreshedSummary = recalculateAndSaveRunSummary(user.tenantId(), result.getRunId());
        Map<String, Object> detail = getResultDetail(result.getId());
        detail.put("runSummaryMetrics", refreshedSummary);
        detail.put("syncedToDataset", syncDataset && !updateMap.isEmpty());
        return detail;
    }

    @Override
    public Map<String, Object> diffRuns(UUID baseRunId, UUID targetRunId) {
        UserContext user = requireUser();
        RagEvalRunEntity baseRun = requireRun(user.tenantId(), baseRunId);
        RagEvalRunEntity targetRun = requireRun(user.tenantId(), targetRunId);

        List<RagEvalResultEntity> baseResults = loadRunResultsForSummary(user.tenantId(), baseRun.getId());
        List<RagEvalResultEntity> targetResults = loadRunResultsForSummary(user.tenantId(), targetRun.getId());
        Map<String, Object> diff = analyzer.diffRuns(baseResults, targetResults);
        diff.put("baseRunName", baseRun.getRunName());
        diff.put("targetRunName", targetRun.getRunName());
        return diff;
    }

    @Override
    public String exportRunJsonl(UUID runId) {
        UserContext user = requireUser();
        requireRun(user.tenantId(), runId);
        List<RagEvalResultEntity> results = resultMapper.selectList(new LambdaQueryWrapper<RagEvalResultEntity>()
                .eq(RagEvalResultEntity::getTenantId, user.tenantId())
                .eq(RagEvalResultEntity::getRunId, runId)
                .orderByAsc(RagEvalResultEntity::getCreatedAt));
        StringBuilder sb = new StringBuilder(results.size() * 1024);
        for (RagEvalResultEntity r : results) {
            sb.append(toJson(toResultDetailView(r))).append('\n');
        }
        return sb.toString();
    }

    /** 异步评测任务执行上下文。 */
    private record RunExecutionContext(
            UUID runId,
            UserContext user,
            KnowledgeBaseEntity kb,
            List<RagEvalQueryEntity> queries,
            KbRetrievalConfig retrievalConfig,
            int topK,
            int traceTopN,
            AtomicBoolean cancelFlag
    ) {}

    /**
     * 后台虚拟线程受控并发执行整轮评测。
     *
     * @param ctx 异步评测任务执行上下文
     */
    private void executeRunAsync(RunExecutionContext ctx) {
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
                    .set(RagEvalRunEntity::getSummaryMetrics, toJson(summary), JSONB_MAPPING)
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
                    .set(RagEvalRunEntity::getErrorMessage, truncate(ex.getMessage(), 500))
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
                parseStringList(q.getGoldDocIds()),
                parseStringList(q.getGoldDocNames()),
                parseStringList(q.getGoldChunkIds())
        );
        RagEvalAnalyzer.QueryEvalOutcome outcome = analyzer.evaluate(spec, trace);

        OffsetDateTime now = OffsetDateTime.now();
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
        entity.setRouteMetrics(toJson(trace.metrics()));
        entity.setGoldTrace(toJson(outcome.goldTraces()));
        entity.setTopCandidates(toJson(outcome.labeledCandidates()));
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
                .set(RagEvalRunEntity::getSummaryMetrics, toJson(summary), JSONB_MAPPING)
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
            if (hasText(c.docId())) {
                docIds.add(c.docId());
            }
            if (hasText(c.docName())) {
                docNames.add(c.docName());
            }
            if (hasText(c.chunkId())) {
                chunkIds.add(c.chunkId());
            }
        } else if (c.relevanceLabel() == RagEvalConstants.RELEVANCE_RELEVANT) {
            if (hasText(c.docId())) {
                docIds.remove(c.docId());
            }
            if (hasText(c.docName())) {
                docNames.remove(c.docName());
            }
            if (hasText(c.chunkId())) {
                chunkIds.remove(c.chunkId());
            }
        }
    }

    /**
     * 刷新评测集的 Query 总数与域外题计数。
     *
     * @param tenantId  租户 ID
     * @param datasetId 评测集 ID
     * @return 长度为 2 的数组，依次为总问句数与域外题数
     */
    private int[] refreshDatasetCounts(String tenantId, UUID datasetId) {
        long total = queryMapper.selectCount(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, tenantId)
                .eq(RagEvalQueryEntity::getDatasetId, datasetId));
        long ood = queryMapper.selectCount(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, tenantId)
                .eq(RagEvalQueryEntity::getDatasetId, datasetId)
                .eq(RagEvalQueryEntity::getOod, true));
        datasetMapper.update(new LambdaUpdateWrapper<RagEvalDatasetEntity>()
                .eq(RagEvalDatasetEntity::getId, datasetId)
                .eq(RagEvalDatasetEntity::getTenantId, tenantId)
                .set(RagEvalDatasetEntity::getQueryCount, (int) total)
                .set(RagEvalDatasetEntity::getOodCount, (int) ood)
                .set(RagEvalDatasetEntity::getUpdatedAt, OffsetDateTime.now()));
        return new int[]{(int) total, (int) ood};
    }

    /**
     * 获取当前认证用户上下文，缺失租户信息时抛出业务异常。
     *
     * @return 当前用户上下文
     */
    private UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null || !hasText(user.tenantId())) {
            // 未获取到当前认证用户上下文
            throw BusinessException.of(RetrievalErrorCode.EVAL_USER_CONTEXT_MISSING);
        }
        return user;
    }

    /**
     * 校验目标知识库存在且当前用户具备数据范围访问权限。
     *
     * @param tenantId 租户 ID
     * @param kbId     知识库 ID
     * @return 知识库实体
     */
    private KnowledgeBaseEntity requireKb(String tenantId, UUID kbId) {
        KnowledgeBaseEntity kb = kbMapper.selectOne(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .eq(KnowledgeBaseEntity::getTenantId, tenantId));
        if (kb == null) {
            // 目标知识库不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.EVAL_KB_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(kb.getOrgId(), kb.getUserId());
        return kb;
    }

    /**
     * 校验目标评测集存在且当前用户具备数据范围访问权限。
     *
     * @param tenantId  租户 ID
     * @param datasetId 评测集 ID
     * @return 评测集实体
     */
    private RagEvalDatasetEntity requireDataset(String tenantId, UUID datasetId) {
        RagEvalDatasetEntity ds = datasetMapper.selectOne(new LambdaQueryWrapper<RagEvalDatasetEntity>()
                .eq(RagEvalDatasetEntity::getId, datasetId)
                .eq(RagEvalDatasetEntity::getTenantId, tenantId));
        if (ds == null) {
            // 评测集不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.EVAL_DATASET_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(ds.getOrgId(), ds.getUserId());
        return ds;
    }

    /**
     * 校验目标评测实验存在且当前用户具备数据范围访问权限。
     *
     * @param tenantId 租户 ID
     * @param runId    评测实验 ID
     * @return 评测实验实体
     */
    private RagEvalRunEntity requireRun(String tenantId, UUID runId) {
        RagEvalRunEntity run = runMapper.selectOne(new LambdaQueryWrapper<RagEvalRunEntity>()
                .eq(RagEvalRunEntity::getId, runId)
                .eq(RagEvalRunEntity::getTenantId, tenantId));
        if (run == null) {
            // 评测实验不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.EVAL_RUN_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(run.getOrgId(), run.getUserId());
        return run;
    }

    /**
     * 校验目标评测明细存在且其所属评测实验在当前用户数据范围权限内。
     *
     * @param tenantId 租户 ID
     * @param resultId 评测明细 ID
     * @return 评测明细实体
     */
    private RagEvalResultEntity requireResult(String tenantId, UUID resultId) {
        RagEvalResultEntity result = resultMapper.selectOne(new LambdaQueryWrapper<RagEvalResultEntity>()
                .eq(RagEvalResultEntity::getId, resultId)
                .eq(RagEvalResultEntity::getTenantId, tenantId));
        if (result == null) {
            // 评测明细不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.EVAL_RESULT_NOT_FOUND);
        }
        if (result.getRunId() != null) {
            requireRun(tenantId, result.getRunId());
        }
        return result;
    }

    /**
     * 批量加载知识库 ID 到名称的映射，用于列表视图组装。
     *
     * @param tenantId 租户 ID
     * @param kbIds    知识库 ID 列表
     * @return 知识库 ID 与名称映射
     */
    private Map<UUID, String> loadKbNames(String tenantId, List<UUID> kbIds) {
        List<UUID> unique = kbIds.stream().filter(id -> id != null).distinct().toList();
        if (unique.isEmpty()) {
            return Map.of();
        }
        List<KnowledgeBaseEntity> kbs = kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .select(KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getName)
                .eq(KnowledgeBaseEntity::getTenantId, tenantId)
                .in(KnowledgeBaseEntity::getId, unique));
        Map<UUID, String> map = new HashMap<>(kbs.size() * 2);
        for (KnowledgeBaseEntity kb : kbs) {
            map.put(kb.getId(), kb.getName());
        }
        return map;
    }

    /**
     * 批量加载评测集 ID 到名称的映射，用于实验列表视图组装。
     *
     * @param tenantId 租户 ID
     * @param dsIds    评测集 ID 列表
     * @return 评测集 ID 与名称映射
     */
    private Map<UUID, String> loadDatasetNames(String tenantId, List<UUID> dsIds) {
        List<UUID> unique = dsIds.stream().filter(id -> id != null).distinct().toList();
        if (unique.isEmpty()) {
            return Map.of();
        }
        List<RagEvalDatasetEntity> list = datasetMapper.selectList(new LambdaQueryWrapper<RagEvalDatasetEntity>()
                .select(RagEvalDatasetEntity::getId, RagEvalDatasetEntity::getName)
                .eq(RagEvalDatasetEntity::getTenantId, tenantId)
                .in(RagEvalDatasetEntity::getId, unique));
        Map<UUID, String> map = new HashMap<>(list.size() * 2);
        for (RagEvalDatasetEntity ds : list) {
            map.put(ds.getId(), ds.getName());
        }
        return map;
    }

    /**
     * 将评测集实体转换为前端展示视图 Map。
     *
     * @param d      评测集实体
     * @param kbName 关联知识库名称
     * @return 评测集视图 Map
     */
    private Map<String, Object> toDatasetView(RagEvalDatasetEntity d, String kbName) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("kbId", d.getKbId());
        m.put("kbName", kbName != null ? kbName : "");
        m.put("name", d.getName());
        m.put("description", d.getDescription());
        m.put("queryCount", d.getQueryCount());
        m.put("oodCount", d.getOodCount());
        m.put("createdAt", d.getCreatedAt());
        m.put("updatedAt", d.getUpdatedAt());
        return m;
    }

    /**
     * 将评测问句实体转换为前端展示视图 Map。
     *
     * @param q 评测问句实体
     * @return 评测问句视图 Map
     */
    private Map<String, Object> toQueryView(RagEvalQueryEntity q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", q.getId());
        m.put("datasetId", q.getDatasetId());
        m.put("queryText", q.getQueryText());
        m.put("ood", Boolean.TRUE.equals(q.getOod()));
        m.put("goldDocIds", parseStringList(q.getGoldDocIds()));
        m.put("goldDocNames", parseStringList(q.getGoldDocNames()));
        m.put("goldChunkIds", parseStringList(q.getGoldChunkIds()));
        m.put("tags", parseStringList(q.getTags()));
        m.put("remark", q.getRemark());
        m.put("createdAt", q.getCreatedAt());
        return m;
    }

    /**
     * 将评测实验实体转换为前端展示视图 Map。
     *
     * @param r           评测实验实体
     * @param datasetName 关联评测集名称
     * @param kbName      关联知识库名称
     * @return 评测实验视图 Map
     */
    private Map<String, Object> toRunView(RagEvalRunEntity r, String datasetName, String kbName) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("datasetId", r.getDatasetId());
        m.put("datasetName", datasetName != null ? datasetName : "");
        m.put("kbId", r.getKbId());
        m.put("kbName", kbName != null ? kbName : "");
        m.put("runName", r.getRunName());
        m.put("status", r.getStatus());
        m.put("totalCount", r.getTotalCount());
        m.put("completedCount", r.getCompletedCount());
        m.put("traceTopN", r.getTraceTopN());
        m.put("configSnapshot", parseJsonMap(r.getConfigSnapshot()));
        m.put("summaryMetrics", parseJsonMap(r.getSummaryMetrics()));
        m.put("errorMessage", r.getErrorMessage());
        m.put("startedAt", r.getStartedAt());
        m.put("finishedAt", r.getFinishedAt());
        m.put("createdAt", r.getCreatedAt());
        return m;
    }

    /**
     * 将评测明细实体转换为列表摘要视图 Map（不含大体积候选追踪详情）。
     *
     * @param r 评测明细实体
     * @return 评测明细摘要视图 Map
     */
    private Map<String, Object> toResultSummaryView(RagEvalResultEntity r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("runId", r.getRunId());
        m.put("queryId", r.getQueryId());
        m.put("queryText", r.getQueryText());
        m.put("ood", Boolean.TRUE.equals(r.getOod()));
        m.put("goldDocIds", parseStringList(r.getGoldDocIds()));
        m.put("goldDocNames", parseStringList(r.getGoldDocNames()));
        m.put("hitAt1", r.getHitAt1());
        m.put("hitAt5", r.getHitAt5());
        m.put("recallAt10", r.getRecallAt10());
        m.put("mrrAt10", r.getMrrAt10());
        m.put("ndcgAt10", r.getNdcgAt10());
        m.put("oodRejected", r.getOodRejected());
        m.put("latencyMs", r.getLatencyMs());
        m.put("autoErrorType", r.getAutoErrorType());
        m.put("humanErrorType", r.getHumanErrorType());
        m.put("effectiveErrorType", hasText(r.getHumanErrorType()) ? r.getHumanErrorType() : r.getAutoErrorType());
        m.put("humanNote", r.getHumanNote());
        m.put("reviewed", Boolean.TRUE.equals(r.getReviewed()));
        m.put("updatedAt", r.getUpdatedAt());
        return m;
    }

    /**
     * 将评测明细实体转换为完整详情视图 Map（含路由指标、标准答案追踪与 Top-N 候选追踪）。
     *
     * @param r 评测明细实体
     * @return 评测明细详情视图 Map
     */
    private Map<String, Object> toResultDetailView(RagEvalResultEntity r) {
        Map<String, Object> m = toResultSummaryView(r);
        m.put("routeMetrics", parseJsonMap(r.getRouteMetrics()));
        m.put("goldTrace", parseGoldTraces(r.getGoldTrace()));
        m.put("topCandidates", parseCandidateTraces(r.getTopCandidates()));
        return m;
    }

    /**
     * 校验并规范化人工归因错误类型编码。
     *
     * @param raw 原始错因编码
     * @return 规范化后的 {@link EvalErrorType} 名称
     */
    private String validateErrorType(String raw) {
        try {
            return EvalErrorType.valueOf(raw.trim().toUpperCase()).name();
        } catch (IllegalArgumentException ex) {
            // 不支持的归因类型：{0}
            throw BusinessException.of(RetrievalErrorCode.EVAL_ERROR_TYPE_UNSUPPORTED, raw);
        }
    }

    /**
     * 将 JSON 字符串反序列化为知识库检索配置对象（解析失败时回退默认配置）。
     *
     * @param json 检索配置 JSON
     * @return 检索配置对象
     */
    private KbRetrievalConfig parseRetrievalConfig(String json) {
        return JsonSupport.readObject(objectMapper, json, KbRetrievalConfig.class, KbRetrievalConfig.defaults());
    }

    /**
     * 将 JSON 数组反序列化为字符串列表。
     *
     * @param json JSON 字符串
     * @return 字符串列表
     */
    private List<String> parseStringList(String json) {
        return JsonSupport.readStringList(objectMapper, json);
    }

    /**
     * 将 JSON 对象字符串反序列化为键值 Map。
     *
     * @param json JSON 字符串
     * @return 键值 Map
     */
    private Map<String, Object> parseJsonMap(String json) {
        return JsonSupport.readMap(objectMapper, json);
    }

    /**
     * 将 JSON 字符串反序列化为候选追踪列表。
     *
     * @param json 候选追踪 JSON
     * @return 候选追踪列表
     */
    private List<CandidateTrace> parseCandidateTraces(String json) {
        return JsonSupport.readList(objectMapper, json, new TypeReference<>() {
        });
    }

    /**
     * 将 JSON 字符串反序列化为标准答案追踪列表。
     *
     * @param json 标准答案追踪 JSON
     * @return 标准答案追踪列表
     */
    private List<GoldDocTrace> parseGoldTraces(String json) {
        return JsonSupport.readList(objectMapper, json, new TypeReference<>() {
        });
    }

    /**
     * 将对象安全序列化为 JSON 字符串。
     *
     * @param obj 待序列化对象
     * @return JSON 字符串
     */
    private String toJson(Object obj) {
        return JsonSupport.toJson(objectMapper, obj);
    }

    /**
     * 清洗字符串列表，过滤空白项并去除首尾空格。
     *
     * @param raw 原始字符串列表
     * @return 清洗后的字符串列表
     */
    private List<String> cleanList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> cleaned = new ArrayList<>();
        for (String s : raw) {
            if (hasText(s)) {
                cleaned.add(s.trim());
            }
        }
        return cleaned;
    }

    /**
     * 判断字符串是否非空且包含非空白字符。
     *
     * @param s 待检查字符串
     * @return 是否有有效文本
     */
    private boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    /**
     * 尝试将字符串解析为 UUID，格式非法或为空时返回 {@code null}。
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
            log.debug("忽略非 UUID 格式组织标识: {}", raw);
            return null;
        }
    }

    /**
     * 按最大长度安全截断字符串，入参为空时返回空串。
     *
     * @param s      原始字符串
     * @param maxLen 最大保留字符数
     * @return 截断后的字符串
     */
    private String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }
}
