package com.cudx.cloud.retrieval.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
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
import com.cudx.cloud.retrieval.enums.EvalRunStatus;
import com.cudx.cloud.retrieval.enums.RetrievalErrorCode;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalDatasetMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalQueryMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalResultMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalRunMapper;
import com.cudx.cloud.retrieval.pipeline.RetrievalPipeline;
import com.cudx.cloud.retrieval.service.RagEvalAnalyzer;
import com.cudx.cloud.retrieval.service.RagEvalService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * RAG 检索评测集、异步评测实验执行与 Top-20 候选错误归因服务实现。
 */
@Slf4j
@Service
public class RagEvalServiceImpl implements RagEvalService {

    private final ExecutorService evalExecutor = UserContextHolder.wrapExecutor(
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("cudx-rag-eval-", 0).factory())
    );
    private final Map<UUID, AtomicBoolean> cancelFlags = new ConcurrentHashMap<>();

    private final RagEvalDatasetMapper datasetMapper;
    private final RagEvalQueryMapper queryMapper;
    private final RagEvalRunMapper runMapper;
    private final RagEvalResultMapper resultMapper;
    private final RagEvalViewAndLookupSupport viewAndLookup;
    private final RagEvalRunExecutionSupport runExecution;
    private TransactionTemplate transactionTemplate;

    /**
     * 注入编程式事务模板（可选，兼容轻量单元测试）。
     *
     * @param transactionTemplate 编程式事务模板
     */
    @Autowired(required = false)
    public void setTransactionTemplate(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 构造 RAG 检索评测与归因服务。
     *
     * @param datasetMapper     评测集持久化接口
     * @param queryMapper       评测问句持久化接口
     * @param runMapper         评测实验持久化接口
     * @param resultMapper      评测明细持久化接口
     * @param kbMapper          知识库持久化接口
     * @param retrievalPipeline 检索链路执行器
     * @param analyzer          评测指标与归因分析器
     * @param objectMapper      JSON 序列化器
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
        this.viewAndLookup = new RagEvalViewAndLookupSupport(
                datasetMapper, queryMapper, runMapper, resultMapper, kbMapper, objectMapper
        );
        this.runExecution = new RagEvalRunExecutionSupport(
                queryMapper, runMapper, resultMapper, retrievalPipeline, analyzer,
                this.viewAndLookup, evalExecutor, cancelFlags, () -> this.transactionTemplate
        );
    }

    /**
     * 容器销毁时优雅关闭评测虚拟线程执行器。
     */
    @PreDestroy
    public void shutdown() {
        cancelFlags.values().forEach(flag -> flag.set(true));
        evalExecutor.shutdown();
    }

    /**
     * 分页查询检索评测集列表。
     *
     * @param query 评测集分页查询条件
     * @return 评测集分页结果
     */
    @Override
    public PageResult<Map<String, Object>> pageDatasets(EvalDatasetPageQuery query) {
        UserContext user = viewAndLookup.requireUser();
        LambdaQueryWrapper<RagEvalDatasetEntity> wrapper = new LambdaQueryWrapper<RagEvalDatasetEntity>()
                .eq(RagEvalDatasetEntity::getTenantId, user.tenantId())
                .eq(query.getKbId() != null, RagEvalDatasetEntity::getKbId, query.getKbId())
                .like(viewAndLookup.hasText(query.getKeyword()), RagEvalDatasetEntity::getName, query.getKeyword())
                .orderByDesc(RagEvalDatasetEntity::getUpdatedAt);
        DataScopeHelper.apply(wrapper, user, RagEvalDatasetEntity::getOrgId, RagEvalDatasetEntity::getUserId);

        Page<RagEvalDatasetEntity> page = datasetMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
        Map<UUID, String> kbNames = viewAndLookup.loadKbNames(
                user.tenantId(), page.getRecords().stream().map(RagEvalDatasetEntity::getKbId).toList()
        );
        List<Map<String, Object>> rows = page.getRecords().stream()
                .map(d -> viewAndLookup.toDatasetView(d, kbNames.get(d.getKbId())))
                .toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    /**
     * 创建检索评测集。
     *
     * @param req 创建评测集请求
     * @return 新建评测集视图
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("创建检索评测集")
    public Map<String, Object> createDataset(RagEvalRequests.SaveDatasetRequest req) {
        UserContext user = viewAndLookup.requireUser();
        if (req == null || req.kbId() == null || !viewAndLookup.hasText(req.name())) {
            // 评测集名称与关联知识库不能为空
            throw BusinessException.of(RetrievalErrorCode.EVAL_DATASET_NAME_AND_KB_REQUIRED);
        }
        KnowledgeBaseEntity kb = viewAndLookup.requireKb(user.tenantId(), req.kbId());

        RagEvalDatasetEntity entity = new RagEvalDatasetEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(user.tenantId());
        entity.setOrgId(viewAndLookup.parseUuidOrNull(user.activeOrgId()));
        entity.setUserId(user.userId());
        entity.setKbId(kb.getId());
        entity.setName(req.name().trim());
        entity.setDescription(req.description() != null ? req.description().trim() : "");
        entity.setQueryCount(0);
        entity.setOodCount(0);
        datasetMapper.insert(entity);
        return viewAndLookup.toDatasetView(entity, kb.getName());
    }

    /**
     * 删除检索评测集及其关联的实验、明细与问句记录。
     *
     * @param datasetId 评测集 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除检索评测集", snapshot = true)
    public void deleteDataset(UUID datasetId) {
        UserContext user = viewAndLookup.requireUser();
        // 先获取评测集排他锁（阻止并发 startRun），再按有序 runId 获取实验排他锁（阻止并发结果写入）
        runMapper.lockDatasetExclusive(datasetId);
        RagEvalDatasetEntity dataset = viewAndLookup.requireDataset(user.tenantId(), datasetId);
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

    /**
     * 分页查询评测集下的问句条目。
     *
     * @param datasetId 评测集 ID
     * @param query     问句分页查询条件
     * @return 问句分页结果
     */
    @Override
    public PageResult<Map<String, Object>> pageQueries(UUID datasetId, EvalQueryPageQuery query) {
        UserContext user = viewAndLookup.requireUser();
        viewAndLookup.requireDataset(user.tenantId(), datasetId);

        LambdaQueryWrapper<RagEvalQueryEntity> wrapper = new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                .eq(RagEvalQueryEntity::getDatasetId, datasetId)
                .eq(query.getOod() != null, RagEvalQueryEntity::getOod, query.getOod())
                .like(viewAndLookup.hasText(query.getKeyword()), RagEvalQueryEntity::getQueryText, query.getKeyword())
                .orderByAsc(RagEvalQueryEntity::getCreatedAt);

        Page<RagEvalQueryEntity> page = queryMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
        List<Map<String, Object>> rows = page.getRecords().stream().map(viewAndLookup::toQueryView).toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    /**
     * 批量导入检索评测集问句并刷新统计计数。
     *
     * @param datasetId 评测集 ID
     * @param req       批量导入问句请求
     * @return 导入结果统计
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("批量导入检索评测集 Query")
    public Map<String, Object> importQueries(UUID datasetId, RagEvalRequests.ImportQueriesRequest req) {
        UserContext user = viewAndLookup.requireUser();
        RagEvalDatasetEntity dataset = viewAndLookup.requireDataset(user.tenantId(), datasetId);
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
        for (RagEvalRequests.ImportQueryItem item : req.items()) {
            if (item == null || !viewAndLookup.hasText(item.queryText())) {
                continue;
            }
            RagEvalQueryEntity entity = new RagEvalQueryEntity();
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(user.tenantId());
            entity.setDatasetId(dataset.getId());
            entity.setQueryText(item.queryText().trim());
            entity.setOod(Boolean.TRUE.equals(item.ood()));
            entity.setGoldDocIds(viewAndLookup.toJson(viewAndLookup.cleanList(item.goldDocIds())));
            entity.setGoldDocNames(viewAndLookup.toJson(viewAndLookup.cleanList(item.goldDocNames())));
            entity.setGoldChunkIds(viewAndLookup.toJson(viewAndLookup.cleanList(item.goldChunkIds())));
            entity.setTags(viewAndLookup.toJson(viewAndLookup.cleanList(item.tags())));
            entity.setRemark(item.remark() != null ? item.remark().trim() : "");
            queryMapper.insert(entity);
            imported++;
        }

        int[] counts = viewAndLookup.refreshDatasetCounts(user.tenantId(), dataset.getId());
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("datasetId", dataset.getId());
        resp.put("importedCount", imported);
        resp.put("queryCount", counts[0]);
        resp.put("oodCount", counts[1]);
        return resp;
    }

    /**
     * 删除评测集中的单条问句并刷新计数。
     *
     * @param datasetId 评测集 ID
     * @param queryId   问句 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteQuery(UUID datasetId, UUID queryId) {
        UserContext user = viewAndLookup.requireUser();
        viewAndLookup.requireDataset(user.tenantId(), datasetId);
        queryMapper.delete(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, user.tenantId())
                .eq(RagEvalQueryEntity::getDatasetId, datasetId)
                .eq(RagEvalQueryEntity::getId, queryId));
        viewAndLookup.refreshDatasetCounts(user.tenantId(), datasetId);
    }

    /**
     * 分页查询检索评测实验列表。
     *
     * @param query 评测实验分页查询条件
     * @return 评测实验分页结果
     */
    @Override
    public PageResult<Map<String, Object>> pageRuns(EvalRunPageQuery query) {
        UserContext user = viewAndLookup.requireUser();
        LambdaQueryWrapper<RagEvalRunEntity> wrapper = new LambdaQueryWrapper<RagEvalRunEntity>()
                .eq(RagEvalRunEntity::getTenantId, user.tenantId())
                .eq(query.getDatasetId() != null, RagEvalRunEntity::getDatasetId, query.getDatasetId())
                .eq(query.getKbId() != null, RagEvalRunEntity::getKbId, query.getKbId())
                .eq(viewAndLookup.hasText(query.getStatus()), RagEvalRunEntity::getStatus, query.getStatus())
                .orderByDesc(RagEvalRunEntity::getCreatedAt);
        DataScopeHelper.apply(wrapper, user, RagEvalRunEntity::getOrgId, RagEvalRunEntity::getUserId);

        Page<RagEvalRunEntity> page = runMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
        Map<UUID, String> kbNames = viewAndLookup.loadKbNames(
                user.tenantId(), page.getRecords().stream().map(RagEvalRunEntity::getKbId).toList()
        );
        Map<UUID, String> dsNames = viewAndLookup.loadDatasetNames(
                user.tenantId(), page.getRecords().stream().map(RagEvalRunEntity::getDatasetId).toList()
        );
        List<Map<String, Object>> rows = page.getRecords().stream()
                .map(r -> viewAndLookup.toRunView(r, dsNames.get(r.getDatasetId()), kbNames.get(r.getKbId())))
                .toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    /**
     * 获取单轮评测实验详情。
     *
     * @param runId 评测实验 ID
     * @return 评测实验详情视图
     */
    @Override
    public Map<String, Object> getRunDetail(UUID runId) {
        UserContext user = viewAndLookup.requireUser();
        RagEvalRunEntity run = viewAndLookup.requireRun(user.tenantId(), runId);
        Map<UUID, String> kbNames = viewAndLookup.loadKbNames(user.tenantId(), List.of(run.getKbId()));
        Map<UUID, String> dsNames = viewAndLookup.loadDatasetNames(user.tenantId(), List.of(run.getDatasetId()));
        return viewAndLookup.toRunView(run, dsNames.get(run.getDatasetId()), kbNames.get(run.getKbId()));
    }

    /**
     * 发起一轮 RAG 检索评测实验，并在事务提交后异步执行。
     *
     * @param req 发起评测实验请求
     * @return 新建评测实验视图
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("发起 RAG 检索评测实验")
    public Map<String, Object> startRun(RagEvalRequests.StartEvalRunRequest req) {
        return runExecution.startRun(req);
    }

    /**
     * 取消排队中或运行中的评测实验。
     *
     * @param runId 评测实验 ID
     * @return 更新后的评测实验详情视图
     */
    @Override
    public Map<String, Object> cancelRun(UUID runId) {
        UserContext user = viewAndLookup.requireUser();
        RagEvalRunEntity run = viewAndLookup.requireRun(user.tenantId(), runId);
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

    /**
     * 删除评测实验及其全部评测明细。
     *
     * @param runId 评测实验 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除检索评测实验", snapshot = true)
    public void deleteRun(UUID runId) {
        UserContext user = viewAndLookup.requireUser();
        // 获取实验级排他锁，与后台结果写入短事务严格串行，消除孤立结果窗口
        runMapper.lockRunExclusive(runId);
        RagEvalRunEntity run = viewAndLookup.requireRun(user.tenantId(), runId);
        AtomicBoolean flag = cancelFlags.remove(run.getId());
        if (flag != null) {
            flag.set(true);
        }
        resultMapper.delete(new LambdaQueryWrapper<RagEvalResultEntity>()
                .eq(RagEvalResultEntity::getTenantId, user.tenantId())
                .eq(RagEvalResultEntity::getRunId, run.getId()));
        runMapper.deleteById(run.getId());
    }

    /**
     * 分页查询指定评测实验的问句明细摘要列表。
     *
     * @param runId 评测实验 ID
     * @param query 评测明细分页查询条件
     * @return 评测明细摘要分页结果
     */
    @Override
    public PageResult<Map<String, Object>> pageResults(UUID runId, EvalResultPageQuery query) {
        UserContext user = viewAndLookup.requireUser();
        viewAndLookup.requireRun(user.tenantId(), runId);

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
                .like(viewAndLookup.hasText(query.getKeyword()), RagEvalResultEntity::getQueryText, query.getKeyword())
                .orderByAsc(RagEvalResultEntity::getCreatedAt);

        if (viewAndLookup.hasText(query.getErrorType())) {
            String err = query.getErrorType().trim();
            wrapper.and(w -> w.eq(RagEvalResultEntity::getHumanErrorType, err)
                    .or(inner -> inner.isNull(RagEvalResultEntity::getHumanErrorType)
                            .eq(RagEvalResultEntity::getAutoErrorType, err)));
        }

        Page<RagEvalResultEntity> page = resultMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
        List<Map<String, Object>> rows = page.getRecords().stream().map(viewAndLookup::toResultSummaryView).toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    /**
     * 获取单条评测明细的完整详情视图。
     *
     * @param resultId 评测明细 ID
     * @return 评测明细完整详情视图
     */
    @Override
    public Map<String, Object> getResultDetail(UUID resultId) {
        UserContext user = viewAndLookup.requireUser();
        RagEvalResultEntity result = viewAndLookup.requireResult(user.tenantId(), resultId);
        return viewAndLookup.toResultDetailView(result);
    }

    /**
     * 人工复核并修正检索评测归因与标注。
     *
     * @param resultId 评测明细 ID
     * @param req      人工复核请求
     * @return 更新后的评测明细详情视图
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("人工复核并修正检索评测归因与标注")
    public Map<String, Object> reviewResult(UUID resultId, RagEvalRequests.ReviewEvalResultRequest req) {
        return runExecution.reviewResult(resultId, req);
    }

    /**
     * 对比两轮评测实验的汇总指标与逐题变化明细。
     *
     * @param baseRunId   基线实验 ID
     * @param targetRunId 目标实验 ID
     * @return 实验对比结果 Map
     */
    @Override
    public Map<String, Object> diffRuns(UUID baseRunId, UUID targetRunId) {
        return runExecution.diffRuns(baseRunId, targetRunId);
    }

    /**
     * 导出指定评测实验的明细为 JSONL 文本。
     *
     * @param runId 评测实验 ID
     * @return JSONL 格式文本
     */
    @Override
    public String exportRunJsonl(UUID runId) {
        return runExecution.exportRunJsonl(runId);
    }
}
