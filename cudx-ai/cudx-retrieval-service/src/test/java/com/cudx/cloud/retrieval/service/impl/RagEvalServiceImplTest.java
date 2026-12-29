package com.cudx.cloud.retrieval.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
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
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalDatasetMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalQueryMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalResultMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalRunMapper;
import com.cudx.cloud.retrieval.model.CandidateTrace;
import com.cudx.cloud.retrieval.pipeline.RetrievalPipeline;
import com.cudx.cloud.retrieval.service.RagEvalAnalyzer;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link RagEvalServiceImpl} 评测集管理、异步评测执行、人工复核与对比分析单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RagEvalServiceImplTest {

    @Mock
    private RagEvalDatasetMapper datasetMapper;
    @Mock
    private RagEvalQueryMapper queryMapper;
    @Mock
    private RagEvalRunMapper runMapper;
    @Mock
    private RagEvalResultMapper resultMapper;
    @Mock
    private KnowledgeBaseMapper kbMapper;
    @Mock
    private RetrievalPipeline retrievalPipeline;

    private ObjectMapper objectMapper;
    private RagEvalServiceImpl service;
    private UUID kbId;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        cfg.getTypeHandlerRegistry().register(UUID.class, PostgresUuidTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, KnowledgeBaseEntity.class);
        TableInfoHelper.initTableInfo(assistant, RagEvalDatasetEntity.class);
        TableInfoHelper.initTableInfo(assistant, RagEvalQueryEntity.class);
        TableInfoHelper.initTableInfo(assistant, RagEvalRunEntity.class);
        TableInfoHelper.initTableInfo(assistant, RagEvalResultEntity.class);
    }

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        service = new RagEvalServiceImpl(
                datasetMapper, queryMapper, runMapper, resultMapper,
                kbMapper, retrievalPipeline, new RagEvalAnalyzer(), objectMapper);
        kbId = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                "u1", "admin", "t1",
                Set.of("ADMIN"), Set.of(), true,
                UUID.randomUUID().toString(), "HQ", DataScopeType.ALL, Set.of()
        ));
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("评测集分页、创建、Query 批量导入/分页/删除与级联删除评测集")
    void datasetAndQueryCrud_worksEndToEnd() {
        KnowledgeBaseEntity kb = buildKb(kbId, "研发知识库");
        when(kbMapper.selectOne(any())).thenReturn(kb);

        // 非法创建拦截
        assertThrows(BusinessException.class, () -> service.createDataset(null));
        assertThrows(BusinessException.class, () -> service.createDataset(new RagEvalRequests.SaveDatasetRequest(kbId, " ", "")));

        // 创建评测集
        Map<String, Object> created = service.createDataset(new RagEvalRequests.SaveDatasetRequest(kbId, "基线集", "描述"));
        UUID dsId = (UUID) created.get("id");
        assertNotNull(dsId);
        assertEquals("研发知识库", created.get("kbName"));

        // 分页评测集
        RagEvalDatasetEntity ds = buildDataset(dsId, kbId, "基线集");
        Page<RagEvalDatasetEntity> dsPage = new Page<>(1, 10);
        dsPage.setRecords(List.of(ds));
        dsPage.setTotal(1);
        when(datasetMapper.selectPage(any(), any())).thenReturn(dsPage);
        when(kbMapper.selectList(any())).thenReturn(List.of(kb));
        EvalDatasetPageQuery dq = new EvalDatasetPageQuery();
        dq.setKbId(kbId);
        dq.setKeyword("基线");
        assertEquals(1, service.pageDatasets(dq).total());

        // 批量导入 Query
        when(datasetMapper.selectOne(any())).thenReturn(ds);
        assertThrows(BusinessException.class, () -> service.importQueries(dsId, new RagEvalRequests.ImportQueriesRequest(false, List.of())));
        when(queryMapper.selectCount(any())).thenReturn(2L).thenReturn(1L);
        Map<String, Object> imp = service.importQueries(dsId, new RagEvalRequests.ImportQueriesRequest(
                true,
                List.of(
                        new RagEvalRequests.ImportQueryItem("什么是 RAG？", false, List.of("d1"), List.of("doc1.md"), List.of("c1"), List.of("faq"), "备注"),
                        new RagEvalRequests.ImportQueryItem("今天天气？", true, List.of(), List.of(), List.of(), List.of("ood"), "")
                )));
        assertEquals(2, imp.get("importedCount"));
        assertEquals(2, imp.get("queryCount"));
        assertEquals(1, imp.get("oodCount"));

        // 分页与删除单条 Query
        RagEvalQueryEntity qEntity = buildQuery(dsId, "什么是 RAG？", false);
        Page<RagEvalQueryEntity> qPage = new Page<>(1, 10);
        qPage.setRecords(List.of(qEntity));
        qPage.setTotal(1);
        when(queryMapper.selectPage(any(), any())).thenReturn(qPage);
        EvalQueryPageQuery qq = new EvalQueryPageQuery();
        qq.setKeyword("RAG");
        assertEquals(1, service.pageQueries(dsId, qq).total());

        service.deleteQuery(dsId, qEntity.getId());
        verify(queryMapper, atLeastOnce()).delete(any());

        // 级联删除评测集
        when(runMapper.selectList(any())).thenReturn(List.of());
        service.deleteDataset(dsId);
        verify(datasetMapper).deleteById(dsId);
    }

    @Test
    @DisplayName("发起异步评测实验、采样落库、分页查询、取消与删除实验")
    void startRun_executesAsyncAndSupportsCancelAndDelete() {
        UUID dsId = UUID.randomUUID();
        RagEvalDatasetEntity ds = buildDataset(dsId, kbId, "基线集");
        KnowledgeBaseEntity kb = buildKb(kbId, "研发知识库");
        RagEvalQueryEntity q1 = buildQuery(dsId, "如何配置权限？", false);

        when(datasetMapper.selectOne(any())).thenReturn(ds);
        when(kbMapper.selectOne(any())).thenReturn(kb);

        // 空评测集拦截
        when(queryMapper.selectList(any())).thenReturn(List.of());
        assertThrows(BusinessException.class, () -> service.startRun(
                new RagEvalRequests.StartEvalRunRequest(dsId, kbId, "exp-1", 10, 20, true, 0.7, 0.3, 0.2, 1, 20, 2)));

        // 正常启动并异步完成
        when(queryMapper.selectList(any())).thenReturn(List.of(q1));
        CandidateTrace c1 = new CandidateTrace(
                "c1", "d1", "doc1.md", 0, "权限配置", "权限配置指南",
                0.91, 1, 0.85, 1, 0.88, 1, 0.96, 0.96, 1,
                true, true, 0, null
        );
        when(retrievalPipeline.executeWithTrace(any(), anyInt()))
                .thenReturn(new RetrievalPipeline.TraceRetrievalResult(
                        List.of(), Map.of("totalMs", 120L), List.of(c1), List.of(), List.of(), List.of()));
        when(resultMapper.selectList(any())).thenReturn(List.of());
        RagEvalRunEntity runningStub = buildRun(UUID.randomUUID(), dsId, kbId, "exp-1", EvalRunStatus.RUNNING.name());
        when(runMapper.update(any())).thenReturn(1);
        when(runMapper.selectOne(any())).thenReturn(runningStub);
        when(runMapper.selectById(any())).thenReturn(runningStub);

        Map<String, Object> started = service.startRun(
                new RagEvalRequests.StartEvalRunRequest(dsId, kbId, "exp-1", 10, 20, true, 0.7, 0.3, 0.2, 1, 20, 2));
        UUID runId = (UUID) started.get("id");
        assertNotNull(runId);

        // 等待异步虚拟线程完成采样落库与最终状态收敛（4 次 update：RUNNING -> 进度 -> 汇总 -> COMPLETED），
        // 避免后台线程仍在调用 runMapper 时主线程并发 stubbing 触发 Mockito 竞态
        verify(resultMapper, timeout(3000).times(1)).insert(any(RagEvalResultEntity.class));
        verify(runMapper, timeout(3000).times(4)).update(any());

        // 分页实验、详情、取消、删除
        RagEvalRunEntity runEntity = buildRun(runId, dsId, kbId, "exp-1", EvalRunStatus.RUNNING.name());
        Page<RagEvalRunEntity> runPage = new Page<>(1, 10);
        runPage.setRecords(List.of(runEntity));
        runPage.setTotal(1);
        when(runMapper.selectPage(any(), any())).thenReturn(runPage);
        when(kbMapper.selectList(any())).thenReturn(List.of(kb));
        when(datasetMapper.selectList(any())).thenReturn(List.of(ds));
        assertEquals(1, service.pageRuns(new EvalRunPageQuery()).total());

        when(runMapper.selectOne(any())).thenReturn(runEntity);
        assertEquals("exp-1", service.getRunDetail(runId).get("runName"));
        assertNotNull(service.cancelRun(runId));

        service.deleteRun(runId);
        verify(runMapper).deleteById(runId);
    }

    @Test
    @DisplayName("结果分页、详情、人工复核同步评测集重算指标、A/B Diff 与 JSONL 导出")
    void resultsReviewDiffAndExport_coverFullAttributionFlow() throws Exception {
        UUID dsId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID run2Id = UUID.randomUUID();
        UUID queryId = UUID.randomUUID();
        UUID resultId = UUID.randomUUID();

        RagEvalRunEntity run1 = buildRun(runId, dsId, kbId, "baseline", EvalRunStatus.COMPLETED.name());
        RagEvalRunEntity run2 = buildRun(run2Id, dsId, kbId, "v2", EvalRunStatus.COMPLETED.name());
        when(runMapper.selectOne(any())).thenReturn(run1);

        CandidateTrace cand = new CandidateTrace(
                "c-new", "d-new", "new.md", 0, "同事件报道", "同事件补充报道",
                0.85, 1, 0.80, 1, 0.82, 1, 0.95, 0.95, 1,
                true, true, 0, null
        );
        RagEvalResultEntity res = buildResult(resultId, runId, dsId, queryId, objectMapper.writeValueAsString(List.of(cand)));

        // 分页结果（带 errorType 过滤）
        Page<RagEvalResultEntity> rPage = new Page<>(1, 10);
        rPage.setRecords(List.of(res));
        rPage.setTotal(1);
        when(resultMapper.selectPage(any(), any())).thenReturn(rPage);
        EvalResultPageQuery rq = new EvalResultPageQuery();
        rq.setErrorType(EvalErrorType.RANKING_ERROR.name());
        rq.setKeyword("RAG");
        PageResult<Map<String, Object>> pageRes = service.pageResults(runId, rq);
        assertEquals(1, pageRes.total());

        // 人工复核 + syncToDataset=true 同步回写评测集并重算汇总
        RagEvalQueryEntity qEntity = buildQuery(dsId, "什么是 RAG？", false);
        qEntity.setId(queryId);
        when(resultMapper.selectOne(any())).thenReturn(res);
        when(queryMapper.selectById(queryId)).thenReturn(qEntity);
        when(resultMapper.selectList(any())).thenReturn(List.of(res));

        Map<String, Object> reviewed = service.reviewResult(resultId, new RagEvalRequests.ReviewEvalResultRequest(
                EvalErrorType.LABEL_ISSUE.name(),
                "确认同源正例",
                true,
                List.of(new RagEvalRequests.CandidateLabelUpdate("c-new", 1)),
                true
        ));
        assertEquals(Boolean.TRUE, reviewed.get("syncedToDataset"));
        assertNotNull(reviewed.get("runSummaryMetrics"));
        verify(queryMapper).update(any());
        verify(resultMapper).update(any());

        // A/B 对比与 JSONL 导出
        when(runMapper.selectOne(any())).thenReturn(run1).thenReturn(run2).thenReturn(run1);
        Map<String, Object> diff = service.diffRuns(runId, run2Id);
        assertEquals("baseline", diff.get("baseRunName"));
        assertEquals("v2", diff.get("targetRunName"));

        String jsonl = service.exportRunJsonl(runId);
        assertTrue(jsonl.contains("什么是 RAG？"));

        // 跨组织越权查看/复核其他组织评测实验与明细必须拒绝
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        run1.setOrgId(orgB);
        run1.setUserId("other-user");
        UserContextHolder.set(new UserContext(
                "u-org-a", "alice", "t1",
                Set.of("USER"), Set.of(), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG, Set.of(orgA.toString())
        ));
        when(runMapper.selectOne(any())).thenReturn(run1);
        BusinessException deniedRun = assertThrows(BusinessException.class, () -> service.getRunDetail(runId));
        assertEquals(403, deniedRun.getCode());
        BusinessException deniedResult = assertThrows(BusinessException.class, () -> service.getResultDetail(resultId));
        assertEquals(403, deniedResult.getCode());
    }

    private KnowledgeBaseEntity buildKb(UUID id, String name) {
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(id);
        kb.setTenantId("t1");
        kb.setName(name);
        kb.setRetrievalConfig("{}");
        return kb;
    }

    private RagEvalDatasetEntity buildDataset(UUID id, UUID kbId, String name) {
        RagEvalDatasetEntity ds = new RagEvalDatasetEntity();
        ds.setId(id);
        ds.setTenantId("t1");
        ds.setKbId(kbId);
        ds.setName(name);
        ds.setQueryCount(1);
        ds.setOodCount(0);
        return ds;
    }

    private RagEvalQueryEntity buildQuery(UUID dsId, String text, boolean ood) {
        RagEvalQueryEntity q = new RagEvalQueryEntity();
        q.setId(UUID.randomUUID());
        q.setTenantId("t1");
        q.setDatasetId(dsId);
        q.setQueryText(text);
        q.setOod(ood);
        q.setGoldDocIds("[\"d1\"]");
        q.setGoldDocNames("[\"doc1.md\"]");
        q.setGoldChunkIds("[\"c1\"]");
        q.setTags("[]");
        return q;
    }

    private RagEvalRunEntity buildRun(UUID id, UUID dsId, UUID kbId, String name, String status) {
        RagEvalRunEntity r = new RagEvalRunEntity();
        r.setId(id);
        r.setTenantId("t1");
        r.setDatasetId(dsId);
        r.setKbId(kbId);
        r.setRunName(name);
        r.setStatus(status);
        r.setTotalCount(1);
        r.setCompletedCount(1);
        r.setTraceTopN(20);
        r.setConfigSnapshot("{}");
        r.setSummaryMetrics("{}");
        return r;
    }

    private RagEvalResultEntity buildResult(UUID id, UUID runId, UUID dsId, UUID queryId, String candidatesJson) {
        RagEvalResultEntity r = new RagEvalResultEntity();
        r.setId(id);
        r.setTenantId("t1");
        r.setRunId(runId);
        r.setDatasetId(dsId);
        r.setQueryId(queryId);
        r.setQueryText("什么是 RAG？");
        r.setOod(false);
        r.setGoldDocIds("[\"d1\"]");
        r.setGoldDocNames("[\"doc1.md\"]");
        r.setHitAt1(0.0);
        r.setHitAt5(1.0);
        r.setRecallAt10(1.0);
        r.setMrrAt10(0.5);
        r.setNdcgAt10(0.63);
        r.setLatencyMs(120L);
        r.setAutoErrorType(EvalErrorType.RANKING_ERROR.name());
        r.setReviewed(false);
        r.setRouteMetrics("{}");
        r.setGoldTrace("[]");
        r.setTopCandidates(candidatesJson);
        r.setUpdatedAt(OffsetDateTime.now());
        return r;
    }
}
