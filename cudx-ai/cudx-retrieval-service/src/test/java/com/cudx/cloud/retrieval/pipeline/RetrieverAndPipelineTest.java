package com.cudx.cloud.retrieval.pipeline;

import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.retrieval.chunker.ChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.FixedWindowChunkingStrategy;
import com.cudx.cloud.retrieval.chunker.ParagraphChunkingStrategy;
import com.cudx.cloud.retrieval.client.EmbeddingClient;
import com.cudx.cloud.retrieval.client.RerankClient;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enricher.BreadcrumbPrefixEnricher;
import com.cudx.cloud.retrieval.enricher.ChunkEnricher;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.enums.ParseMode;
import com.cudx.cloud.retrieval.fusion.WeightedRrfFusionStrategy;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import com.cudx.cloud.retrieval.parser.DocumentParser;
import com.cudx.cloud.retrieval.postprocessor.AdjacentWindowPostProcessor;
import com.cudx.cloud.retrieval.retriever.PgLexicalRetriever;
import com.cudx.cloud.retrieval.retriever.PgVectorRetriever;
import com.cudx.cloud.retrieval.retriever.Retriever;
import com.cudx.cloud.retrieval.tokenizer.IcuMultilingualTokenizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link PgVectorRetriever}、{@link PgLexicalRetriever}、{@link IngestionPipeline}、
 * {@link AdjacentWindowPostProcessor} 与 {@link RagCapabilityRegistry} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RetrieverAndPipelineTest {

    @Mock
    private EmbeddingClient embeddingClient;
    @Mock
    private DocumentChunkMapper chunkMapper;

    private final IcuMultilingualTokenizer tokenizer = new IcuMultilingualTokenizer();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    private UserContext sampleUser() {
        return new UserContext("u1", "alice", "tenant-1",
                Set.of("USER"), Set.of(), false, null, null, DataScopeType.ALL, Set.of());
    }

    @Test
    void shouldRetrieveAcrossHeterogeneousEmbeddingModelGroupsAndMergeMaxScore() {
        PgVectorRetriever retriever = new PgVectorRetriever(embeddingClient, chunkMapper);
        try {
            assertNotNull(retriever.describe());

            UUID kb1 = UUID.randomUUID();
            UUID kb2 = UUID.randomUUID();
            UUID kbDefault = UUID.randomUUID();
            UUID modelA = UUID.randomUUID();
            UUID docId = UUID.randomUUID();

            KnowledgeBaseEntity e1 = new KnowledgeBaseEntity();
            e1.setId(kb1);
            e1.setEmbeddingModelId(modelA);
            KnowledgeBaseEntity e2 = new KnowledgeBaseEntity();
            e2.setId(kb2);
            e2.setEmbeddingModelId(UUID.randomUUID());
            KnowledgeBaseEntity eDefault = new KnowledgeBaseEntity();
            eDefault.setId(kbDefault);
            eDefault.setEmbeddingModelId(null);

            RetrievalContext emptyCtx = new RetrievalContext(
                    sampleUser(), "query", List.of(), List.of(), null, Map.of(),
                    Map.of(), KbRetrievalConfig.defaults(), 5, 10, false, null, null
            );
            assertTrue(retriever.retrieve(emptyCtx).chunks().isEmpty());

            when(embeddingClient.embedQueryWithDimension("query", modelA, "tenant-1"))
                    .thenReturn(new EmbeddingClient.QueryEmbeddingResult("[0.1,0.2]", 768));
            when(embeddingClient.embedQueryWithDimension("query", e2.getEmbeddingModelId(), "tenant-1"))
                    .thenReturn(new EmbeddingClient.QueryEmbeddingResult(null, null));
            when(embeddingClient.embedQueryWithDimension("query", null, "tenant-1"))
                    .thenReturn(new EmbeddingClient.QueryEmbeddingResult("[0.3,0.4]", 512));

            Map<String, Object> sharedRowLow = chunkRow("c-shared", docId.toString(), "a.pdf", 0, "low", 0.55);
            Map<String, Object> sharedRowHigh = chunkRow("c-shared", docId.toString(), "a.pdf", 0, "high", 0.91);
            Map<String, Object> extraRow = chunkRow("c-extra", docId.toString(), "b.pdf", 1, "extra", 0.72);

            when(chunkMapper.searchByVector(any()))
                    .thenReturn(List.of(sharedRowLow))
                    .thenReturn(List.of(sharedRowHigh, extraRow));

            RetrievalContext ctx = new RetrievalContext(
                    sampleUser(), "query", List.of(kb1, kb2, kbDefault), List.of(docId), null, Map.of(),
                    Map.of(kb1, e1, kb2, e2, kbDefault, eDefault),
                    KbRetrievalConfig.defaults(), 2, 2, false, null, null
            );

            Retriever.RetrievalChannelResult res = retriever.retrieve(ctx);
            assertEquals("VECTOR", res.channelCode());
            assertEquals(2, res.chunks().size());
            assertEquals("c-shared", res.chunks().getFirst().getChunkId());
            assertEquals(0.91, res.chunks().getFirst().getVectorScore(), 1e-6);
            assertEquals(3, res.metrics().get("modelGroups"));

            // 单独请求知识库文档时，沿用所属模型且不得扩大为整库召回。
            var selected = new RetrievalContext(sampleUser(), "query", List.of(), List.of(docId),
                    null, Map.of(docId, kb1), Map.of(kb1, e1), KbRetrievalConfig.defaults(),
                    5, 10, false, null, null);
            retriever.retrieve(selected);
            verify(embeddingClient, times(2)).embedQueryWithDimension("query", modelA, "tenant-1");
            verify(chunkMapper).searchByVector(org.mockito.ArgumentMatchers.argThat(param ->
                    param.kbIds().isEmpty() && param.docIds().equals(List.of(docId))
                            && param.embeddingDim() == 768));

            // 异常分组安全跳过
            when(chunkMapper.searchByVector(any())).thenThrow(new RuntimeException("pg error"));
            RetrievalContext docOnlyCtx = new RetrievalContext(
                    sampleUser(), "query", List.of(), List.of(docId), UUID.randomUUID(), Map.of(),
                    Map.of(), KbRetrievalConfig.defaults(), 5, 10, false, null, null
            );
            assertTrue(retriever.retrieve(docOnlyCtx).chunks().isEmpty());
        } finally {
            retriever.shutdown();
        }
    }

    @Test
    void shouldRetrieveLexicalHitsAndDegradeGracefullyOnError() {
        PgLexicalRetriever retriever = new PgLexicalRetriever(tokenizer, chunkMapper);
        assertNotNull(retriever.describe());

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("chunk_id", "c-1");
        row.put("doc_id", UUID.randomUUID().toString());
        row.put("file_name", "spec.md");
        row.put("chunk_index", 2);
        row.put("content", "PostgreSQL 混合检索");
        row.put("chunk_type", "CHILD");
        row.put("chunk_mode", "PARENT_CHILD");
        row.put("parent_chunk_id", "p-1");
        row.put("parent_index", 0);
        row.put("parent_content", "父块完整文本");
        row.put("heading_path", "第1章 > 检索");
        row.put("page_no", 4);
        row.put("kw_score", 0.83);

        when(chunkMapper.searchByKeyword(any())).thenReturn(List.of(row));

        RetrievalContext ctx = new RetrievalContext(
                sampleUser(), "PostgreSQL 混合检索", List.of(UUID.randomUUID()), List.of(), null, Map.of(),
                Map.of(), KbRetrievalConfig.defaults(), 5, 10, false, null, null
        );
        Retriever.RetrievalChannelResult ok = retriever.retrieve(ctx);
        assertEquals("LEXICAL", ok.channelCode());
        assertEquals(1, ok.chunks().size());
        assertEquals(0.83, ok.chunks().getFirst().getKeywordScore(), 1e-6);
        assertTrue(ok.chunks().getFirst().isParentChild());
        assertEquals(4, ok.chunks().getFirst().getPageNo());

        when(chunkMapper.searchByKeyword(any())).thenThrow(new RuntimeException("tsquery error"));
        Retriever.RetrievalChannelResult degraded = retriever.retrieve(ctx);
        assertTrue(degraded.chunks().isEmpty());
    }

    @Test
    void shouldExpandAdjacentWindowAndSkipParentChildOrError() {
        AdjacentWindowPostProcessor processor = new AdjacentWindowPostProcessor(chunkMapper);
        assertEquals("ADJACENT_WINDOW", processor.code());
        assertEquals(30, processor.order());
        assertNotNull(processor.describe());

        UUID docId = UUID.randomUUID();
        ScoredChunk std = new ScoredChunk();
        std.setChunkId("c1");
        std.setDocId(docId.toString());
        std.setChunkIndex(2);
        std.setChunkType(ChunkType.STANDARD);
        std.setChunkMode("STANDARD");
        std.setContent("middle");

        ScoredChunk child = new ScoredChunk();
        child.setChunkId("c2");
        child.setDocId(docId.toString());
        child.setChunkIndex(0);
        child.setChunkType(ChunkType.CHILD);
        child.setChunkMode("PARENT_CHILD");
        child.setParentContent("parent full");

        ScoredChunk badDoc = new ScoredChunk();
        badDoc.setChunkId("c3");
        badDoc.setDocId("not-a-uuid");
        badDoc.setChunkIndex(1);
        badDoc.setChunkType(ChunkType.STANDARD);
        badDoc.setChunkMode("STANDARD");
        badDoc.setContent("original");

        // window=0 不扩展
        RetrievalContext noWinCtx = new RetrievalContext(
                sampleUser(), "q", List.of(), List.of(), null, Map.of(), Map.of(),
                new KbRetrievalConfig(0.65, 0.35, 0.0, 0, false), 5, 10, false, null, null
        );
        assertTrue(processor.process(List.of(), noWinCtx).isEmpty());
        assertEquals(1, processor.process(List.of(std), noWinCtx).size());
        assertFalse(std.isAdjacentExpanded());

        // window=1 正常扩展
        when(chunkMapper.selectAdjacentChunks(any())).thenReturn(List.of(
                Map.of("content", "prev"),
                Map.of("content", "middle"),
                Map.of("content", "next")
        ));
        RetrievalContext winCtx = new RetrievalContext(
                sampleUser(), "q", List.of(), List.of(), null, Map.of(), Map.of(),
                new KbRetrievalConfig(0.65, 0.35, 0.0, 1, false), 5, 10, false, null, null
        );
        List<ScoredChunk> out = processor.process(List.of(std, child, badDoc), winCtx);
        assertEquals(3, out.size());
        assertTrue(std.isAdjacentExpanded());
        assertEquals("prev\n\nmiddle\n\nnext", std.effectiveContent());
        assertFalse(child.isAdjacentExpanded());
        assertFalse(badDoc.isAdjacentExpanded());
    }

    @Test
    void shouldExecuteIngestionPipelineForParentAndChildChunksAndStripNullBytes() throws Exception {
        DocumentParser fakeParser = new DocumentParser() {
            @Override
            public String code() {
                return "FAKE_PARSER";
            }

            @Override
            public int order() {
                return 10;
            }

            @Override
            public boolean supports(String fileType, ParseMode mode) {
                return "txt".equals(fileType);
            }

            @Override
            public ParsedDocument parse(ParseInput input) {
                return new ParsedDocument(input.fileName(), input.fileType(), code(), 2, Map.of(), List.of(
                        new DocumentBlock(0, BlockType.PARAGRAPH, 0, List.of("第1章"), 1, "段落\u0000内容", List.of(), Map.of())
                ));
            }

            @Override
            public RagCapabilityDescriptor describe() {
                return new RagCapabilityDescriptor("PARSER", code(), "Fake", "desc", true, Map.of());
            }
        };

        ChunkingStrategy fakeChunker = new ChunkingStrategy() {
            @Override
            public String code() {
                return "PARENT_CHILD";
            }

            @Override
            public boolean supports(ChunkStrategy strategy) {
                return strategy == ChunkStrategy.PARENT_CHILD;
            }

            @Override
            public List<ChunkDraft> chunk(ParsedDocument document, ChunkOptions options) {
                return List.of(
                        new ChunkDraft(ChunkType.PARENT, 0, 0, "父块\u0000正文", "父块\u0000正文", 10, List.of("第1章"), 1, Map.of("k", "v")),
                        new ChunkDraft(ChunkType.CHILD, 0, 0, "子块1\u0000内容", "子块1\u0000内容", 5, List.of("第1章"), 1, Map.of("k", "v1")),
                        new ChunkDraft(ChunkType.CHILD, 1, 0, "子块2内容", "子块2内容", 5, List.of("第1章"), 1, Map.of())
                );
            }

            @Override
            public RagCapabilityDescriptor describe() {
                return new RagCapabilityDescriptor("CHUNKER", code(), "PC", "desc", true, Map.of());
            }
        };

        ChunkEnricher enricher = new BreadcrumbPrefixEnricher(tokenizer);
        IngestionPipeline pipeline = new IngestionPipeline(
                List.of(fakeParser), List.of(fakeChunker), List.of(enricher),
                tokenizer, embeddingClient, chunkMapper, objectMapper
        );

        UUID kbId = UUID.randomUUID();
        UUID docId = UUID.randomUUID();
        UUID embId = UUID.randomUUID();
        when(embeddingClient.embedBatchWithDimension(any(), eq(embId), eq("tenant-1")))
                .thenReturn(new EmbeddingClient.BatchEmbeddingResult(Arrays.asList("[0.1,0.2]", null), 2));

        IngestionPipeline.IngestResult result = pipeline.execute(new IngestionPipeline.IngestCommand(
                "tenant-1", UUID.randomUUID(), kbId, docId, null, embId,
                "demo.txt", "txt", "hello".getBytes(StandardCharsets.UTF_8),
                ChunkStrategy.PARENT_CHILD, "", 500, 50, KbIngestionConfig.defaults()
        ));

        assertEquals("FAKE_PARSER", result.parserCode());
        assertEquals(2, result.totalPages());
        assertEquals(2, result.chunkCount());
        assertEquals(1, result.embeddedCount());
        assertEquals(2, result.embeddingDim());

        ArgumentCaptor<DocumentChunkMapper.ChunkInsertParam> captor =
                ArgumentCaptor.forClass(DocumentChunkMapper.ChunkInsertParam.class);
        verify(chunkMapper, times(3)).insertChunk(captor.capture());
        List<DocumentChunkMapper.ChunkInsertParam> inserted = captor.getAllValues();
        assertEquals("PARENT", inserted.get(0).chunkType());
        assertFalse(inserted.get(0).content().contains("\u0000"));
        assertEquals("CHILD", inserted.get(1).chunkType());
        assertEquals(inserted.get(0).id(), inserted.get(1).parentChunkId());
        assertEquals("[0.1,0.2]", inserted.get(1).embedding());
        assertEquals(2, inserted.get(1).embeddingDim());
        assertEquals(embId, inserted.get(1).embeddingModelId());
        assertNull(inserted.get(0).embeddingModelId());
        assertNull(inserted.get(2).embeddingModelId());
    }

    @Test
    void shouldExportAllRegisteredCapabilitiesInRegistry() {
        DocumentParser parser = mock(DocumentParser.class);
        when(parser.describe()).thenReturn(new RagCapabilityDescriptor("PARSER", "P1", "P1", "d", true, Map.of()));

        PgLexicalRetriever lexical = new PgLexicalRetriever(tokenizer, chunkMapper);
        AdjacentWindowPostProcessor post = new AdjacentWindowPostProcessor(chunkMapper);
        RagCapabilityRegistry registry = new RagCapabilityRegistry(
                List.of(parser),
                List.of(new ParagraphChunkingStrategy(tokenizer), new FixedWindowChunkingStrategy(tokenizer)),
                List.of(new BreadcrumbPrefixEnricher(tokenizer)),
                List.of(tokenizer),
                List.of(lexical),
                List.of(new WeightedRrfFusionStrategy()),
                List.of(post)
        );

        Map<String, List<RagCapabilityDescriptor>> caps = registry.listCapabilities();
        assertEquals(7, caps.size());
        assertEquals(1, caps.get("parsers").size());
        assertEquals(2, caps.get("chunkers").size());
        assertEquals(1, caps.get("enrichers").size());
        assertEquals(1, caps.get("tokenizers").size());
        assertEquals(1, caps.get("retrievers").size());
        assertEquals(1, caps.get("fusionStrategies").size());
        assertEquals(1, caps.get("postProcessors").size());
    }

    @Test
    void shouldSkipZeroWeightChannelInRetrievalPipeline() {
        Retriever vecRetriever = mock(Retriever.class);
        Retriever lexRetriever = mock(Retriever.class);
        when(vecRetriever.channelCode()).thenReturn(RagConstants.CHANNEL_VECTOR);
        when(lexRetriever.channelCode()).thenReturn(RagConstants.CHANNEL_LEXICAL);

        ScoredChunk c1 = new ScoredChunk();
        c1.setChunkId("c1");
        c1.setDocId("d1");
        c1.setVectorScore(0.92);
        c1.setKeywordScore(0.88);
        when(vecRetriever.retrieve(any())).thenReturn(new Retriever.RetrievalChannelResult(
                RagConstants.CHANNEL_VECTOR, List.of(c1), 10L, Map.of("embedMs", 5L, "vectorMs", 5L)));
        when(lexRetriever.retrieve(any())).thenReturn(new Retriever.RetrievalChannelResult(
                RagConstants.CHANNEL_LEXICAL, List.of(c1), 12L, Map.of("keywordMs", 12L)));

        RetrievalPipeline pipeline = new RetrievalPipeline(
                List.of(vecRetriever, lexRetriever),
                new WeightedRrfFusionStrategy(),
                mock(RerankClient.class),
                List.of()
        );
        try {
            // 纯向量模式（keywordWeight=0）：必须跳过词法召回器
            RetrievalContext vecOnlyCtx = new RetrievalContext(
                    sampleUser(), "测试纯向量", List.of(), List.of(), null, Map.of(), Map.of(),
                    new KbRetrievalConfig(1.0, 0.0, 0.0, 0, false), 5, 25, false, null, null
            );
            RetrievalPipeline.RetrievalResult vecRes = pipeline.execute(vecOnlyCtx);
            assertEquals(1, vecRes.hits().size());
            verify(vecRetriever, times(1)).retrieve(any());
            verify(lexRetriever, times(0)).retrieve(any());

            // 纯词法模式（vectorWeight=0）：必须跳过向量召回器
            RetrievalContext kwOnlyCtx = new RetrievalContext(
                    sampleUser(), "测试纯词法", List.of(), List.of(), null, Map.of(), Map.of(),
                    new KbRetrievalConfig(0.0, 1.0, 0.0, 0, false), 5, 25, false, null, null
            );
            RetrievalPipeline.RetrievalResult kwRes = pipeline.execute(kwOnlyCtx);
            assertEquals(1, kwRes.hits().size());
            verify(vecRetriever, times(1)).retrieve(any());
            verify(lexRetriever, times(1)).retrieve(any());
        } finally {
            pipeline.shutdown();
        }
    }

    private Map<String, Object> chunkRow(String chunkId, String docId, String fileName, int idx, String content, double vecScore) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("chunk_id", chunkId);
        row.put("doc_id", docId);
        row.put("file_name", fileName);
        row.put("chunk_index", idx);
        row.put("content", content);
        row.put("chunk_type", "STANDARD");
        row.put("chunk_mode", "STANDARD");
        row.put("vec_score", vecScore);
        return row;
    }
}
