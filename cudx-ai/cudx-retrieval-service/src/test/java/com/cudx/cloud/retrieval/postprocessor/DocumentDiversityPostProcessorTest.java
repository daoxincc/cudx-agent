package com.cudx.cloud.retrieval.postprocessor;

import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link DocumentDiversityPostProcessor} 单元测试：验证软性文档配额、单文档自动补齐与跨文档近重复顺延行为。
 */
class DocumentDiversityPostProcessorTest {

    private final DocumentDiversityPostProcessor processor = new DocumentDiversityPostProcessor();

    @Test
    void shouldPromoteDiverseDocumentsOverDuplicateChunksFromSameDoc() {
        List<ScoredChunk> input = List.of(
                chunk("c1", "doc-A", 0.99, "国家统计局发布2023年7月制造业采购经理指数PMI为49.3%，比上月上升0.3个百分点。"),
                chunk("c2", "doc-B", 0.98, "7月份非制造业商务活动指数为51.5%，继续位于扩张区间，服务业保持稳定恢复。"),
                chunk("c3", "doc-B", 0.97, "综合PMI产出指数为51.1%，表明我国企业生产经营总体继续保持扩张态势。"),
                chunk("c4", "doc-B", 0.96, "从行业看，航空运输、电信广播电视及卫星传输服务、互联网软件等行业位于高位景气区间。"),
                chunk("c5", "doc-C", 0.95, "7月份大型企业PMI为50.3%，产需两端同步回暖，装备制造业景气水平明显提升。")
        );

        List<ScoredChunk> output = processor.process(input, dummyContext(3));
        assertEquals(5, output.size());
        // Top-3 应覆盖 doc-A、doc-B、doc-C，而不是 doc-A + doc-B*2
        assertEquals("c1", output.get(0).getChunkId());
        assertEquals("c2", output.get(1).getChunkId());
        assertEquals("c5", output.get(2).getChunkId());
        // doc-B 的其余高分切片应按原分序顺延在后，不丢失
        assertEquals("c3", output.get(3).getChunkId());
        assertEquals("c4", output.get(4).getChunkId());
    }

    @Test
    void shouldPreserveAllChunksForSingleDocumentKnowledgeBase() {
        List<ScoredChunk> input = List.of(
                chunk("c1", "doc-only", 0.95, "第一章总则规定了平台的基本安全治理框架与核心职责边界。"),
                chunk("c2", "doc-only", 0.90, "第二章数据分类分级明确了敏感数据加密存储与脱敏展示要求。"),
                chunk("c3", "doc-only", 0.85, "第三章审计追踪要求所有写操作保留操作人、时间与变更快照。")
        );

        List<ScoredChunk> output = processor.process(input, dummyContext(3));
        assertEquals(List.of("c1", "c2", "c3"), output.stream().map(ScoredChunk::getChunkId).toList());
    }

    @Test
    void shouldKeepOriginalOrderWhenAllCandidatesBelongToDistinctDocs() {
        List<ScoredChunk> input = List.of(
                chunk("c1", "doc-1", 0.99, "报道一内容"),
                chunk("c2", "doc-2", 0.98, "报道二内容"),
                chunk("c3", "doc-3", 0.94, "报道三内容")
        );

        List<ScoredChunk> output = processor.process(input, dummyContext(3));
        assertEquals(List.of("c1", "c2", "c3"), output.stream().map(ScoredChunk::getChunkId).toList());
    }

    @Test
    void shouldRespectConfiguredMaxChunksPerDocAndUnlimitedZero() {
        List<ScoredChunk> input = List.of(
                chunk("c1", "doc-A", 0.99, "片段1"),
                chunk("c2", "doc-A", 0.98, "片段2"),
                chunk("c3", "doc-A", 0.97, "片段3"),
                chunk("c4", "doc-B", 0.95, "片段4")
        );

        KbRetrievalConfig capTwo = new KbRetrievalConfig(0.75, 0.25, 0.0, 0, true, 5, 20, 2);
        List<ScoredChunk> outCapTwo = processor.process(input, dummyContext(3, capTwo));
        assertEquals(List.of("c1", "c2", "c4", "c3"), outCapTwo.stream().map(ScoredChunk::getChunkId).toList());

        KbRetrievalConfig unlimited = new KbRetrievalConfig(0.75, 0.25, 0.0, 0, true, 5, 20, 0);
        List<ScoredChunk> outUnlimited = processor.process(input, dummyContext(3, unlimited));
        assertEquals(List.of("c1", "c2", "c3", "c4"), outUnlimited.stream().map(ScoredChunk::getChunkId).toList());
    }

    private ScoredChunk chunk(String chunkId, String docId, double score, String content) {
        ScoredChunk c = new ScoredChunk();
        c.setChunkId(chunkId);
        c.setDocId(docId);
        c.setFileName(docId + ".md");
        c.setContent(content);
        c.setFinalScore(score);
        c.setRerankScore(score);
        return c;
    }

    private RetrievalContext dummyContext(int topK) {
        return dummyContext(topK, KbRetrievalConfig.defaults());
    }

    private RetrievalContext dummyContext(int topK, KbRetrievalConfig cfg) {
        UserContext user = new UserContext("default", "u1", "tester", Set.of("ADMIN"), Set.of(), true);
        return new RetrievalContext(
                user, "测试查询", List.of(), List.of(), null, Map.of(), Map.of(),
                cfg, topK, topK * 3, true, null, null
        );
    }
}
