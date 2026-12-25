package com.cudx.cloud.retrieval.service;

import com.cudx.cloud.retrieval.entity.RagEvalResultEntity;
import com.cudx.cloud.retrieval.enums.EvalErrorType;
import com.cudx.cloud.retrieval.model.CandidateTrace;
import com.cudx.cloud.retrieval.model.ChannelRankEntry;
import com.cudx.cloud.retrieval.pipeline.RetrievalPipeline;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RagEvalAnalyzer} 核心指标计算、错误归因漏斗与 A/B Diff 单元测试。
 */
class RagEvalAnalyzerTest {

    private final RagEvalAnalyzer analyzer = new RagEvalAnalyzer();

    @Test
    @DisplayName("常规题正例排第1应判定为 PASS 且所有指标为 1.0")
    void evaluate_passWhenGoldAtRank1() {
        CandidateTrace c1 = candidate("c1", "doc-1", "a.md", 1, 0.92D, true, true);
        CandidateTrace c2 = candidate("c2", "doc-2", "b.md", 2, 0.45D, true, true);
        RetrievalPipeline.TraceRetrievalResult trace = new RetrievalPipeline.TraceRetrievalResult(
                List.of(), Map.of(), List.of(c1, c2),
                List.of(new ChannelRankEntry("doc-1", "a.md", "c1", 1, 0.88D)),
                List.of(new ChannelRankEntry("doc-1", "a.md", "c1", 1, 0.80D)),
                List.of(new ChannelRankEntry("doc-1", "a.md", "c1", 1, 0.95D))
        );

        RagEvalAnalyzer.QueryEvalOutcome outcome = analyzer.evaluate(
                new RagEvalAnalyzer.QueryGoldSpec(false, List.of("doc-1"), List.of("a.md"), List.of()),
                trace
        );

        assertEquals(EvalErrorType.PASS, outcome.autoErrorType());
        assertEquals(1.0D, outcome.hitAt1());
        assertEquals(1.0D, outcome.hitAt5());
        assertEquals(1.0D, outcome.recallAt10());
        assertEquals(1.0D, outcome.mrrAt10());
        assertEquals(1.0D, outcome.ndcgAt10());
    }

    @Test
    @DisplayName("单路召回命中但未进 Top-20 应判定为融合截断 FUSION_DROP")
    void evaluate_fusionDropWhenSingleChannelHitButNotInTopN() {
        CandidateTrace c1 = candidate("c2", "doc-2", "b.md", 1, 0.50D, true, true);
        RetrievalPipeline.TraceRetrievalResult trace = new RetrievalPipeline.TraceRetrievalResult(
                List.of(), Map.of(), List.of(c1),
                List.of(new ChannelRankEntry("doc-gold", "gold.md", "cg", 28, 0.72D)),
                List.of(),
                List.of()
        );

        RagEvalAnalyzer.QueryEvalOutcome outcome = analyzer.evaluate(
                new RagEvalAnalyzer.QueryGoldSpec(false, List.of("doc-gold"), List.of("gold.md"), List.of()),
                trace
        );

        assertEquals(EvalErrorType.FUSION_DROP, outcome.autoErrorType());
        assertEquals(1, outcome.goldTraces().size());
        assertEquals(28, outcome.goldTraces().getFirst().vectorRank());
    }

    @Test
    @DisplayName("双路均未召回正例应判定为纯召回错误 RECALL_MISS")
    void evaluate_recallMissWhenBothChannelsMissed() {
        CandidateTrace c1 = candidate("c2", "doc-2", "b.md", 1, 0.40D, true, true);
        RetrievalPipeline.TraceRetrievalResult trace = new RetrievalPipeline.TraceRetrievalResult(
                List.of(), Map.of(), List.of(c1), List.of(), List.of(), List.of()
        );

        RagEvalAnalyzer.QueryEvalOutcome outcome = analyzer.evaluate(
                new RagEvalAnalyzer.QueryGoldSpec(false, List.of("doc-gold"), List.of("gold.md"), List.of()),
                trace
        );

        assertEquals(EvalErrorType.RECALL_MISS, outcome.autoErrorType());
        assertEquals(0.0D, outcome.recallAt10());
    }

    @Test
    @DisplayName("正例进 Top-20 但被阈值过滤应判定为 THRESHOLD_ERROR")
    void evaluate_thresholdErrorWhenGoldFilteredOut() {
        CandidateTrace c1 = candidate("c1", "doc-gold", "gold.md", 1, 0.28D, false, false);
        RetrievalPipeline.TraceRetrievalResult trace = new RetrievalPipeline.TraceRetrievalResult(
                List.of(), Map.of(), List.of(c1), List.of(), List.of(), List.of()
        );

        RagEvalAnalyzer.QueryEvalOutcome outcome = analyzer.evaluate(
                new RagEvalAnalyzer.QueryGoldSpec(false, List.of("doc-gold"), List.of("gold.md"), List.of()),
                trace
        );

        assertEquals(EvalErrorType.THRESHOLD_ERROR, outcome.autoErrorType());
    }

    @Test
    @DisplayName("Top-1 高精排分但标注为负例应触发 SUSPECTED_LABEL_NOISE，人工改标正例后重算为 PASS")
    void evaluate_suspectedLabelNoise_andRecomputeAfterHumanRelabel() {
        CandidateTrace c1 = candidate("c1", "doc-other", "other.md", 1, 0.88D, true, true);
        CandidateTrace c2 = candidate("c2", "doc-gold", "gold.md", 2, 0.65D, true, true);
        RetrievalPipeline.TraceRetrievalResult trace = new RetrievalPipeline.TraceRetrievalResult(
                List.of(), Map.of(), List.of(c1, c2), List.of(), List.of(), List.of()
        );

        RagEvalAnalyzer.QueryGoldSpec spec = new RagEvalAnalyzer.QueryGoldSpec(false, List.of("doc-gold"), List.of("gold.md"), List.of());
        RagEvalAnalyzer.QueryEvalOutcome initial = analyzer.evaluate(spec, trace);
        assertEquals(EvalErrorType.SUSPECTED_LABEL_NOISE, initial.autoErrorType());
        assertEquals(0.0D, initial.hitAt1());

        // 人工确认 c1 实际是漏标正例
        List<CandidateTrace> relabeled = List.of(
                initial.labeledCandidates().get(0).withHumanRelevanceLabel(1),
                initial.labeledCandidates().get(1)
        );
        RagEvalAnalyzer.QueryEvalOutcome afterHuman = analyzer.recomputeFromCandidates(spec, relabeled, initial.goldTraces());
        assertEquals(1.0D, afterHuman.hitAt1());
        assertEquals(1.0D, afterHuman.recallAt10());
        assertEquals(EvalErrorType.PASS, afterHuman.autoErrorType());
    }

    @Test
    @DisplayName("域外题返回候选应判定为 OOD_FALSE_POSITIVE，空返回应判定为 PASS")
    void evaluate_oodDetection() {
        CandidateTrace c1 = candidate("c1", "doc-1", "a.md", 1, 0.60D, true, true);
        RetrievalPipeline.TraceRetrievalResult hitTrace = new RetrievalPipeline.TraceRetrievalResult(
                List.of(), Map.of(), List.of(c1), List.of(), List.of(), List.of()
        );
        RagEvalAnalyzer.QueryEvalOutcome fp = analyzer.evaluate(
                new RagEvalAnalyzer.QueryGoldSpec(true, List.of(), List.of(), List.of()), hitTrace
        );
        assertEquals(EvalErrorType.OOD_FALSE_POSITIVE, fp.autoErrorType());
        assertFalse(fp.oodRejected());

        CandidateTrace filtered = candidate("c1", "doc-1", "a.md", 1, 0.15D, false, false);
        RetrievalPipeline.TraceRetrievalResult passTrace = new RetrievalPipeline.TraceRetrievalResult(
                List.of(), Map.of(), List.of(filtered), List.of(), List.of(), List.of()
        );
        RagEvalAnalyzer.QueryEvalOutcome ok = analyzer.evaluate(
                new RagEvalAnalyzer.QueryGoldSpec(true, List.of(), List.of(), List.of()), passTrace
        );
        assertEquals(EvalErrorType.PASS, ok.autoErrorType());
        assertTrue(ok.oodRejected());
    }

    @Test
    @DisplayName("A/B Diff 应准确识别改进、退化与持平的 Query")
    void diffRuns_detectsImprovedAndRegressed() {
        UUID q1 = UUID.randomUUID();
        UUID q2 = UUID.randomUUID();

        RagEvalResultEntity base1 = resultEntity(q1, 0.0D, 0.0D, EvalErrorType.RECALL_MISS);
        RagEvalResultEntity target1 = resultEntity(q1, 1.0D, 1.0D, EvalErrorType.PASS);
        RagEvalResultEntity base2 = resultEntity(q2, 1.0D, 1.0D, EvalErrorType.PASS);
        RagEvalResultEntity target2 = resultEntity(q2, 0.0D, 0.0D, EvalErrorType.RANKING_ERROR);

        Map<String, Object> diff = analyzer.diffRuns(List.of(base1, base2), List.of(target1, target2));
        assertEquals(1, diff.get("improvedCount"));
        assertEquals(1, diff.get("regressedCount"));
        assertEquals(0, diff.get("unchangedCount"));
    }

    private CandidateTrace candidate(String chunkId, String docId, String docName,
                                     int finalRank, Double rerankScore,
                                     boolean passedThreshold, boolean inFinalTopK) {
        return new CandidateTrace(
                chunkId, docId, docName, 0, "", "snippet",
                0.8D, finalRank, 0.6D, finalRank, 0.7D, finalRank,
                rerankScore, rerankScore != null ? rerankScore : 0.7D, finalRank,
                passedThreshold, inFinalTopK, 0, null
        );
    }

    private RagEvalResultEntity resultEntity(UUID queryId, double recall, double mrr, EvalErrorType err) {
        RagEvalResultEntity e = new RagEvalResultEntity();
        e.setId(UUID.randomUUID());
        e.setQueryId(queryId);
        e.setQueryText("测试问句");
        e.setOod(false);
        e.setHitAt1(mrr >= 1.0D ? 1.0D : 0.0D);
        e.setHitAt5(recall);
        e.setRecallAt10(recall);
        e.setMrrAt10(mrr);
        e.setNdcgAt10(mrr);
        e.setLatencyMs(120L);
        e.setAutoErrorType(err.name());
        e.setReviewed(false);
        return e;
    }
}
