package com.cudx.cloud.retrieval.pipeline;

import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.retrieval.client.RerankClient;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.fusion.WeightedRrfFusionStrategy;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import com.cudx.cloud.retrieval.postprocessor.ParentDeduplicationPostProcessor;
import com.cudx.cloud.retrieval.postprocessor.ScoreThresholdPostProcessor;
import com.cudx.cloud.retrieval.retriever.Retriever;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link RetrievalPipeline} 端到端 RAG 检索质量回归测试套件。
 * <p>
 * 覆盖黄金问答 Rerank Top-1 命中、精确编码词法路由、复合多跳拆解合并、精排故障降级、
 * 域外噪声零透出拦截以及虚拟线程并发召回的租户上下文透传。
 */
@ExtendWith(MockitoExtension.class)
class RagRetrievalRegressionTest {

    @Mock
    private RerankClient rerankClient;

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("黄金问答回归：双路召回 + 父子去重 + 动态 Rerank 精排命中 Top-1 且滤除低分噪声")
    void execute_goldenSemanticQueryRanksGoldFirstAndFiltersNoise() {
        ScoredChunk goldChildA = chunk("c-gold-1", "doc-policy", 0, "年假按工龄计算：满1年不满10年享5天年假");
        goldChildA.setChunkType(ChunkType.CHILD);
        goldChildA.setChunkMode("PARENT_CHILD");
        goldChildA.setParentChunkId("parent-leave");
        goldChildA.setVectorScore(0.86);

        ScoredChunk goldChildB = chunk("c-gold-2", "doc-policy", 1, "同父块下的次要补充说明");
        goldChildB.setChunkType(ChunkType.CHILD);
        goldChildB.setChunkMode("PARENT_CHILD");
        goldChildB.setParentChunkId("parent-leave");
        goldChildB.setVectorScore(0.70);

        ScoredChunk distractor = chunk("c-noise", "doc-misc", 0, "办公区绿植养护指南");
        distractor.setVectorScore(0.62);
        distractor.setKeywordScore(0.55);

        Retriever vectorRetriever = stubRetriever(RagConstants.CHANNEL_VECTOR, ctx -> List.of(goldChildA, goldChildB, distractor));
        Retriever lexicalRetriever = stubRetriever(RagConstants.CHANNEL_LEXICAL, ctx -> List.of(distractor, goldChildA));

        // 精排前父块去重后仅剩 2 条候选（goldChildA 与 distractor），Rerank 明确拉开分差
        when(rerankClient.rerankDynamic(any())).thenReturn(new RerankClient.RerankResult(
                Map.of(0, 0.93, 1, 0.04), "bge-reranker-v2"
        ));

        RetrievalPipeline pipeline = newPipeline(vectorRetriever, lexicalRetriever);
        try {
            RetrievalContext ctx = context("员工工作满三年有多少天年假？",
                    new KbRetrievalConfig(0.65, 0.35, 0.25, 0, true), 5, true);

            RetrievalPipeline.RetrievalResult result = pipeline.execute(ctx);

            assertThat(result.hits()).extracting(ScoredChunk::getChunkId).containsExactly("c-gold-1");
            assertThat(result.hits().getFirst().getRerankScore()).isEqualTo(0.93);
            assertThat(result.metrics().get("rerankApplied")).isEqualTo(true);
            assertThat(result.metrics().get("filteredByThreshold")).isEqualTo(1);
        } finally {
            pipeline.shutdown();
        }
    }

    @Test
    @DisplayName("精确编码查询回归：错误码/单号类问句由词法路由主导，精确匹配片段稳居 Top-1")
    void execute_exactCodeQueryPrioritizesLexicalMatch() {
        ScoredChunk exactHit = chunk("c-err-exact", "doc-err", 0, "错误码 ERR-40301 表示当前账号缺少审批权限");
        exactHit.setVectorScore(0.68);
        exactHit.setKeywordScore(0.96);

        ScoredChunk fuzzyVector = chunk("c-err-fuzzy", "doc-err", 1, "系统权限体系总体设计说明");
        fuzzyVector.setVectorScore(0.75);

        Retriever vectorRetriever = stubRetriever(RagConstants.CHANNEL_VECTOR, ctx -> List.of(fuzzyVector, exactHit));
        Retriever lexicalRetriever = stubRetriever(RagConstants.CHANNEL_LEXICAL, ctx -> List.of(exactHit));

        RetrievalPipeline pipeline = newPipeline(vectorRetriever, lexicalRetriever);
        try {
            RetrievalContext ctx = context("ERR-40301",
                    new KbRetrievalConfig(0.75, 0.25, 0.10, 0, false), 3, false);

            RetrievalPipeline.RetrievalResult result = pipeline.execute(ctx);

            assertThat(result.hits()).isNotEmpty();
            assertThat(result.hits().getFirst().getChunkId()).isEqualTo("c-err-exact");
            assertThat(result.metrics().get("queryIntent")).isEqualTo("SHORT_KEYWORD");
            assertThat(((Number) result.metrics().get("keywordWeight")).doubleValue()).isGreaterThan(0.25);
        } finally {
            pipeline.shutdown();
        }
    }

    @Test
    @DisplayName("复合多跳查询回归：拆解子查询并行召回，合并两跳黄金切片且同切片去重取最高分")
    void execute_multiHopQueryMergesSubQueryHitsWithoutDuplicates() {
        Retriever vectorRetriever = stubRetriever(RagConstants.CHANNEL_VECTOR, ctx -> {
            if (ctx.query().contains("审批") && !ctx.query().contains("住宿")) {
                ScoredChunk c2 = chunk("c-approval", "doc-wf", 0, "金额超过 5000 元需总监审批");
                c2.setVectorScore(0.89);
                ScoredChunk sharedHigher = chunk("c-shared", "doc-fin", 2, "财务制度总则");
                sharedHigher.setVectorScore(0.80);
                return List.of(c2, sharedHigher);
            }
            ScoredChunk c1 = chunk("c-reimburse", "doc-fin", 0, "一线城市住宿报销标准为 600 元/晚");
            c1.setVectorScore(0.91);
            ScoredChunk shared = chunk("c-shared", "doc-fin", 2, "财务制度总则");
            shared.setVectorScore(0.65);
            return List.of(c1, shared);
        });
        Retriever lexicalRetriever = stubRetriever(RagConstants.CHANNEL_LEXICAL, ctx -> List.of());

        RetrievalPipeline pipeline = newPipeline(vectorRetriever, lexicalRetriever);
        try {
            String multiHopQuery = "在企业差旅管理规范中，一线城市住宿报销标准是什么，同时超额审批流程和财务核销分别需要哪些步骤？";
            RetrievalContext ctx = context(multiHopQuery,
                    new KbRetrievalConfig(0.75, 0.25, 0.10, 0, false), 5, false);

            RetrievalPipeline.RetrievalResult result = pipeline.execute(ctx);

            assertThat(result.metrics().get("queryIntent")).isEqualTo("COMPLEX_MULTI_HOP");
            assertThat(result.hits()).extracting(ScoredChunk::getChunkId)
                    .containsExactlyInAnyOrder("c-reimburse", "c-approval", "c-shared");
            ScoredChunk mergedShared = result.hits().stream()
                    .filter(c -> "c-shared".equals(c.getChunkId()))
                    .findFirst()
                    .orElseThrow();
            assertThat(mergedShared.getVectorScore()).isEqualTo(0.80);
        } finally {
            pipeline.shutdown();
        }
    }

    @Test
    @DisplayName("精排故障降级回归：Rerank 服务异常时平滑回退 RRF 排序，保障检索结果可用")
    void execute_fallsBackToWeightedRrfWhenRerankThrows() {
        ScoredChunk top = chunk("c-top", "doc-1", 0, "高相关核心条款");
        top.setVectorScore(0.90);
        top.setKeywordScore(0.85);

        Retriever vectorRetriever = stubRetriever(RagConstants.CHANNEL_VECTOR, ctx -> List.of(top));
        Retriever lexicalRetriever = stubRetriever(RagConstants.CHANNEL_LEXICAL, ctx -> List.of(top));
        when(rerankClient.rerankDynamic(any())).thenThrow(new RuntimeException("Read timed out"));

        RetrievalPipeline pipeline = newPipeline(vectorRetriever, lexicalRetriever);
        try {
            RetrievalContext ctx = context("请总结核心条款的主要内容",
                    new KbRetrievalConfig(0.65, 0.35, 0.20, 0, true), 5, true);

            RetrievalPipeline.RetrievalResult result = pipeline.execute(ctx);

            assertThat(result.hits()).extracting(ScoredChunk::getChunkId).containsExactly("c-top");
            assertThat(result.metrics().get("rerankApplied")).isEqualTo(false);
            assertThat(String.valueOf(result.metrics().get("rerankMessage"))).isNotBlank();
        } finally {
            pipeline.shutdown();
        }
    }

    @Test
    @DisplayName("域外噪声拦截回归：无关问题召回的低分切片被阈值全部截断，返回空集避免模型幻觉")
    void execute_rejectsOutOfDomainLowScoreNoise() {
        ScoredChunk lowNoise = chunk("c-ood", "doc-1", 0, "企业内部考勤打卡规则");
        lowNoise.setVectorScore(0.32);
        lowNoise.setKeywordScore(0.18);

        Retriever vectorRetriever = stubRetriever(RagConstants.CHANNEL_VECTOR, ctx -> List.of(lowNoise));
        Retriever lexicalRetriever = stubRetriever(RagConstants.CHANNEL_LEXICAL, ctx -> List.of(lowNoise));

        RetrievalPipeline pipeline = newPipeline(vectorRetriever, lexicalRetriever);
        try {
            RetrievalContext ctx = context("明天火星表面温度是多少度？",
                    new KbRetrievalConfig(0.75, 0.25, 0.50, 0, false), 5, false);

            RetrievalPipeline.RetrievalResult result = pipeline.execute(ctx);

            assertThat(result.hits()).isEmpty();
            assertThat(result.metrics().get("filteredByThreshold")).isEqualTo(1);
        } finally {
            pipeline.shutdown();
        }
    }

    @Test
    @DisplayName("虚拟线程并发召回回归：多通道检索线程完整透传当前租户与用户上下文")
    void execute_propagatesTenantContextAcrossVirtualThreadRetrievers() {
        List<String> observedTenants = new CopyOnWriteArrayList<>();
        UserContext tenantUser = new UserContext(
                "u-rag", "alice", "tenant-rag-isolated",
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        );
        UserContextHolder.set(tenantUser);

        Retriever vectorRetriever = stubRetriever(RagConstants.CHANNEL_VECTOR, ctx -> {
            UserContext current = UserContextHolder.get();
            observedTenants.add(current != null ? current.tenantId() : "MISSING");
            ScoredChunk c = chunk("c-1", "d-1", 0, "内容");
            c.setVectorScore(0.88);
            return List.of(c);
        });
        Retriever lexicalRetriever = stubRetriever(RagConstants.CHANNEL_LEXICAL, ctx -> {
            UserContext current = UserContextHolder.get();
            observedTenants.add(current != null ? current.tenantId() : "MISSING");
            return List.of();
        });

        RetrievalPipeline pipeline = newPipeline(vectorRetriever, lexicalRetriever);
        try {
            RetrievalContext ctx = new RetrievalContext(
                    tenantUser, "知识库检索上下文测试", List.of(UUID.randomUUID()), List.of(),
                    null, Map.of(), Map.of(), new KbRetrievalConfig(0.75, 0.25, 0.10, 0, false),
                    5, 15, false, null, null
            );

            pipeline.execute(ctx);

            assertThat(observedTenants).hasSize(2).containsOnly("tenant-rag-isolated");
        } finally {
            pipeline.shutdown();
        }
    }

    private RetrievalPipeline newPipeline(Retriever vectorRetriever, Retriever lexicalRetriever) {
        return new RetrievalPipeline(
                List.of(vectorRetriever, lexicalRetriever),
                new WeightedRrfFusionStrategy(),
                rerankClient,
                List.of(new ParentDeduplicationPostProcessor(), new ScoreThresholdPostProcessor())
        );
    }

    private static Retriever stubRetriever(String channelCode,
                                           java.util.function.Function<RetrievalContext, List<ScoredChunk>> fn) {
        return new Retriever() {
            @Override
            public String channelCode() {
                return channelCode;
            }

            @Override
            public RetrievalChannelResult retrieve(RetrievalContext context) {
                return new RetrievalChannelResult(channelCode, fn.apply(context), 5L, Map.of());
            }

            @Override
            public RagCapabilityDescriptor describe() {
                return null;
            }
        };
    }

    private static RetrievalContext context(String query, KbRetrievalConfig cfg, int topK, boolean enableRerank) {
        UserContext user = new UserContext(
                "u-1", "tester", "tenant-a",
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        );
        return new RetrievalContext(
                user, query, List.of(UUID.randomUUID()), List.of(), null, Map.of(), Map.of(),
                cfg, topK, 15, enableRerank, null, null
        );
    }

    private static ScoredChunk chunk(String id, String docId, int index, String content) {
        ScoredChunk c = new ScoredChunk();
        c.setChunkId(id);
        c.setDocId(docId);
        c.setChunkIndex(index);
        c.setChunkType(ChunkType.STANDARD);
        c.setChunkMode("STRUCTURE");
        c.setContent(content);
        return c;
    }
}
