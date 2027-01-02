package com.cudx.cloud.retrieval.fusion;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import com.cudx.cloud.retrieval.postprocessor.ParentDeduplicationPostProcessor;
import com.cudx.cloud.retrieval.postprocessor.ScoreThresholdPostProcessor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 加权 RRF 融合、父子去重与相关性阈值过滤单元测试。
 */
class FusionAndPostProcessorTest {

    private final WeightedRrfFusionStrategy fusionStrategy = new WeightedRrfFusionStrategy();
    private final ParentDeduplicationPostProcessor parentDedup = new ParentDeduplicationPostProcessor();
    private final ScoreThresholdPostProcessor thresholdFilter = new ScoreThresholdPostProcessor();

    @Test
    void shouldRespectConfiguredChannelWeightsInWeightedRrf() {
        ScoredChunk c1 = createChunk("c1", "d1", 0);
        c1.setVectorScore(0.92);
        ScoredChunk c2 = createChunk("c2", "d1", 1);
        c2.setKeywordScore(0.88);

        Map<String, List<ScoredChunk>> channels = Map.of(
                RagConstants.CHANNEL_VECTOR, List.of(c1),
                RagConstants.CHANNEL_LEXICAL, List.of(c2)
        );

        List<ScoredChunk> lexicalHeavy = fusionStrategy.fuse(
                channels, new KbRetrievalConfig(0.2, 0.8, 0.0, 0, false)
        );
        assertThat(lexicalHeavy).hasSize(2);
        assertThat(lexicalHeavy.getFirst().getChunkId()).isEqualTo("c2");
        assertThat(lexicalHeavy.getFirst().getFinalScore()).isBetween(0.0, 1.0);
    }

    @Test
    void shouldDeduplicateChildrenUnderSameParentAndFilterByThreshold() {
        ScoredChunk child1 = createChunk("ch1", "d1", 0);
        child1.setChunkType(ChunkType.CHILD);
        child1.setChunkMode("PARENT_CHILD");
        child1.setParentChunkId("parent-A");
        child1.setFinalScore(0.85);

        ScoredChunk child2 = createChunk("ch2", "d1", 1);
        child2.setChunkType(ChunkType.CHILD);
        child2.setChunkMode("PARENT_CHILD");
        child2.setParentChunkId("parent-A");
        child2.setFinalScore(0.72);

        ScoredChunk lowChunk = createChunk("std1", "d2", 0);
        lowChunk.setFinalScore(0.25);

        RetrievalContext ctx = new RetrievalContext(
                null, "test", List.of(), List.of(), null, Map.of(), Map.of(),
                new KbRetrievalConfig(0.65, 0.35, 0.50, 0, false),
                5, 15, false, null, null
        );

        List<ScoredChunk> deduped = parentDedup.process(List.of(child1, child2, lowChunk), ctx);
        assertThat(deduped).extracting(ScoredChunk::getChunkId).containsExactly("ch1", "std1");

        List<ScoredChunk> filtered = thresholdFilter.process(deduped, ctx);
        assertThat(filtered).extracting(ScoredChunk::getChunkId).containsExactly("ch1");
    }

    @Test
    void shouldPreventLowScoreDualChannelNoiseFromBeatingTopVectorHit() {
        ScoredChunk topVectorHit = createChunk("gold", "d1", 70);
        topVectorHit.setVectorScore(0.74);

        ScoredChunk dualNoise = createChunk("noise", "d1", 13);
        dualNoise.setVectorScore(0.58);
        dualNoise.setKeywordScore(0.92);

        List<ScoredChunk> vecList = List.of(
                topVectorHit,
                createChunk("v2", "d1", 1),
                createChunk("v3", "d1", 2),
                createChunk("v4", "d1", 3),
                createChunk("v5", "d1", 4),
                createChunk("v6", "d1", 5),
                createChunk("v7", "d1", 6),
                createChunk("v8", "d1", 7),
                createChunk("v9", "d1", 8),
                dualNoise
        );
        for (int i = 1; i < vecList.size() - 1; i++) {
            vecList.get(i).setVectorScore(0.60);
        }

        List<ScoredChunk> fused = fusionStrategy.fuse(
                Map.of(
                        RagConstants.CHANNEL_VECTOR, vecList,
                        RagConstants.CHANNEL_LEXICAL, List.of(createChunk("k1", "d2", 0), dualNoise)
                ),
                KbRetrievalConfig.defaults()
        );
        assertThat(fused.getFirst().getChunkId()).isEqualTo("gold");
    }

    @Test
    void shouldKeepOutOfDomainLowSimilarityChunksBelowThreshold() {
        ScoredChunk ood = createChunk("ood1", "d1", 0);
        ood.setVectorScore(0.35);
        ood.setKeywordScore(0.25);

        List<ScoredChunk> fused = fusionStrategy.fuse(
                Map.of(
                        RagConstants.CHANNEL_VECTOR, List.of(ood),
                        RagConstants.CHANNEL_LEXICAL, List.of(ood)
                ),
                KbRetrievalConfig.defaults()
        );
        assertThat(fused).hasSize(1);
        assertThat(fused.getFirst().getFinalScore()).isLessThan(0.45);

        RetrievalContext ctx = new RetrievalContext(
                null, "无关域外问题", List.of(), List.of(), null, Map.of(), Map.of(),
                new KbRetrievalConfig(0.75, 0.25, 0.50, 0, false),
                5, 15, false, null, null
        );
        assertThat(thresholdFilter.process(fused, ctx)).isEmpty();
    }

    @Test
    void shouldAdaptScoreThresholdForShortRerankedQueriesWhileBlockingOod() {
        ScoredChunk shortPositive = createChunk("short-pos", "d1", 0);
        shortPositive.setRerankScore(0.07);
        shortPositive.setFinalScore(0.07);

        ScoredChunk oodNoise = createChunk("ood-noise", "d2", 0);
        oodNoise.setRerankScore(0.02);
        oodNoise.setFinalScore(0.02);

        KbRetrievalConfig stdCfg = new KbRetrievalConfig(0.75, 0.25, 0.10, 0, true);
        RetrievalContext shortQueryCtx = new RetrievalContext(
                null, "无线耳机", List.of(), List.of(), null, Map.of(), Map.of(),
                stdCfg, 5, 15, true, null, null
        );
        List<ScoredChunk> shortRes = thresholdFilter.process(List.of(shortPositive, oodNoise), shortQueryCtx);
        assertThat(shortRes).extracting(ScoredChunk::getChunkId).containsExactly("short-pos");

        RetrievalContext longQueryCtx = new RetrievalContext(
                null, "无线降噪蓝牙耳机续航能力评测对比", List.of(), List.of(), null, Map.of(), Map.of(),
                stdCfg, 5, 15, true, null, null
        );
        List<ScoredChunk> longRes = thresholdFilter.process(List.of(shortPositive, oodNoise), longQueryCtx);
        assertThat(longRes).isEmpty();

        KbRetrievalConfig strictCfg = new KbRetrievalConfig(0.75, 0.25, 0.50, 0, true);
        RetrievalContext strictShortCtx = new RetrievalContext(
                null, "无线耳机", List.of(), List.of(), null, Map.of(), Map.of(),
                strictCfg, 5, 15, true, null, null
        );
        assertThat(thresholdFilter.process(List.of(shortPositive), strictShortCtx)).isEmpty();
    }

    private ScoredChunk createChunk(String id, String docId, int index) {
        ScoredChunk c = new ScoredChunk();
        c.setChunkId(id);
        c.setDocId(docId);
        c.setFileName("demo.md");
        c.setChunkIndex(index);
        c.setContent("content-" + id);
        return c;
    }
}
