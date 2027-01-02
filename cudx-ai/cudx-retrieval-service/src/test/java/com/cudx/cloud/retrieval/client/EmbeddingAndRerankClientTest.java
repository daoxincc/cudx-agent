package com.cudx.cloud.retrieval.client;

import com.cudx.cloud.api.admin.client.PlatformAdminClient;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link EmbeddingClient} 与 {@link RerankClient} 本地回环协议、缓存与安全校验单元测试。
 */
@ExtendWith(MockitoExtension.class)
class EmbeddingAndRerankClientTest {

    private static HttpServer server;
    private static String baseUrl;

    @Mock
    private PlatformAdminClient platformAdminClient;

    @BeforeAll
    static void startMockServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/embed", ex -> writeJson(ex, 200,
                "{\"embeddings\":[[0.1,0.2,0.3],[0.4,0.5,0.6]]}"));
        server.createContext("/v1/embeddings", ex -> writeJson(ex, 200,
                "{\"data\":[{\"index\":1,\"embedding\":[0.9,0.8]},{\"index\":0,\"embedding\":[0.1,0.2]}]}"));
        server.createContext("/embed", ex -> writeJson(ex, 200,
                "[[0.5,0.6,0.7,0.8]]"));
        server.createContext("/rerank", ex -> writeJson(ex, 200,
                "[{\"index\":0,\"score\":0.92},{\"index\":1,\"score\":0.31}]"));
        server.createContext("/v1/rerank", ex -> writeJson(ex, 200,
                "{\"results\":[{\"index\":0,\"relevance_score\":0.88},{\"index\":1,\"relevance_score\":0.44}]}"));
        server.createContext("/fail", ex -> writeJson(ex, 500, "{\"error\":\"boom\"}"));
        server.createContext("/mixed/api/embed", ex -> writeJson(ex, 200,
                "{\"embeddings\":[[1,2],[3],[4,\"5\"],[6,null],[7,8]]}"));
        server.createContext("/drift/api/embed", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            writeJson(ex, 200, body.contains("last") ? "{\"embeddings\":[[3,4,5]]}" : "{\"embeddings\":[[1,2]]}");
        });
        server.createContext("/invalid/v1/embeddings", ex -> writeJson(ex, 200,
                "{\"data\":[{\"index\":8,\"embedding\":[1]},{\"index\":0,\"embedding\":[2,3]}]}"));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopMockServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** 数值不合法或维度不一致的切片应保留空位，后续向量不能错位。 */
    @Test
    void invalidVectorsRemainUnembedded() {
        EmbeddingClient client = new EmbeddingClient(platformAdminClient, baseUrl + "/mixed", "model");
        var result = client.embedBatchWithDimension(List.of("a", "b", "c", "d", "e"), null, "t1");
        assertEquals(2, result.dimension());
        assertEquals(java.util.Arrays.asList("[1,2]", null, null, null, "[7,8]"), result.vectors());
    }

    /** 同一文档跨批次时不能以首批维度标记后续不同长度的向量。 */
    @Test
    void rejectDimensionDriftAcrossBatches() {
        EmbeddingClient client = new EmbeddingClient(platformAdminClient, baseUrl + "/drift", "model");
        List<String> inputs = new java.util.ArrayList<>(Collections.nCopies(RagConstants.EMBEDDING_BATCH_SIZE, "a"));
        inputs.add("last");
        var result = client.embedBatchWithDimension(inputs, null, "t1");
        assertEquals(2, result.dimension());
        assertEquals("[1,2]", result.vectors().getFirst());
        assertNull(result.vectors().getLast());
    }

    /** 越界响应不得占用整批的维度判定。 */
    @Test
    void ignoreDimensionFromUnknownInput() {
        EmbeddingClient client = new EmbeddingClient(platformAdminClient, baseUrl, "model");
        UUID id = UUID.randomUUID();
        when(platformAdminClient.getRuntimeConfig(id, "t1")).thenReturn(R.ok(
                runtimeCfg(id, ModelProviderType.OPENAI_COMPATIBLE, ModelType.EMBEDDING,
                        baseUrl + "/invalid", "test", "model")));
        var result = client.embedBatchWithDimension(List.of("a"), id, "t1");
        assertEquals(2, result.dimension());
        assertEquals(List.of("[2,3]"), result.vectors());
    }

    /** 显式模型解析异常不能借用默认模型生成查询和入库向量。 */
    @Test
    void unavailableExplicitModelPreservesEmptyPositions() {
        var client = new EmbeddingClient(platformAdminClient, baseUrl, "fallback");
        UUID id = UuidV7Util.nextId();
        when(platformAdminClient.getRuntimeConfig(id, "t1")).thenThrow(new IllegalStateException("offline"));
        var batch = client.embedBatchWithDimension(List.of("a", "b"), id, "t1");
        assertNull(batch.dimension());
        assertEquals(2, batch.vectors().size());
        assertNull(batch.vectors().getFirst());
        assertNull(batch.vectors().getLast());
        assertNull(client.embedQueryWithDimension("a", id, "t1").vectorLiteral());
        verify(platformAdminClient, times(1)).getRuntimeConfig(id, "t1");
    }

    /** 即使接口返回成功，也不能将其他模型的响应归入本次请求。 */
    @Test
    void rejectMismatchedExplicitModel() {
        var client = new EmbeddingClient(platformAdminClient, baseUrl, "fallback");
        UUID id = UuidV7Util.nextId();
        when(platformAdminClient.getRuntimeConfig(id, "t1")).thenReturn(R.ok(
                runtimeCfg(UuidV7Util.nextId(), ModelProviderType.OPENAI_COMPATIBLE, ModelType.EMBEDDING,
                        baseUrl, "test", "other")));
        assertNull(client.embedQueryWithDimension("a", id, "t1").vectorLiteral());
    }

    @Test
    void shouldEmbedWithFallbackOllamaAndCacheQueryResult() {
        EmbeddingClient client = new EmbeddingClient(platformAdminClient, baseUrl + "/", "nomic-embed-text");

        assertNull(client.embedToPgVectorLiteral("   "));
        assertTrue(client.embedBatchToPgVectorLiterals(List.of()).isEmpty());

        String first = client.embedToPgVectorLiteral("检索测试问句");
        String cached = client.embedToPgVectorLiteral("检索测试问句");
        assertEquals("[0.1,0.2,0.3]", first);
        assertEquals(first, cached);

        List<String> batch = client.embedBatchToPgVectorLiterals(List.of("a", "b"));
        assertEquals(List.of("[0.1,0.2,0.3]", "[0.4,0.5,0.6]"), batch);
    }

    private ModelRuntimeConfig runtimeCfg(UUID id, ModelProviderType providerType, ModelType modelType,
                                          String url, String apiKey, String modelName) {
        return new ModelRuntimeConfig(id, UUID.randomUUID(), "provider", providerType,
                url, apiKey, modelName, modelName, modelType, false, false, 8192, Map.of());
    }

    @Test
    void shouldDispatchOpenAiTeiAndOllamaDynamicEmbeddingModelsAndCacheConfig() {
        EmbeddingClient client = new EmbeddingClient(platformAdminClient, baseUrl, "fallback");
        UUID openaiId = UUID.randomUUID();
        UUID teiId = UUID.randomUUID();
        UUID ollamaId = UUID.randomUUID();

        when(platformAdminClient.getRuntimeConfig(openaiId, "t1")).thenReturn(R.ok(
                runtimeCfg(openaiId, ModelProviderType.OPENAI_COMPATIBLE, ModelType.EMBEDDING,
                        baseUrl, "sk-test", "text-embedding-3-small")
        ));
        EmbeddingClient.BatchEmbeddingResult openaiRes =
                client.embedBatchWithDimension(List.of("first", "second"), openaiId, "t1");
        assertEquals(2, openaiRes.dimension());
        assertEquals(List.of("[0.1,0.2]", "[0.9,0.8]"), openaiRes.vectors());

        // 二次调用命中模型配置缓存
        client.embedBatchWithDimension(List.of("first"), openaiId, "t1");
        verify(platformAdminClient, times(1)).getRuntimeConfig(openaiId, "t1");

        // TEI 协议
        when(platformAdminClient.getRuntimeConfig(teiId, "t1")).thenReturn(R.ok(
                runtimeCfg(teiId, ModelProviderType.TEI, ModelType.EMBEDDING,
                        baseUrl + "/", "sk-tei", "bge-m3")
        ));
        EmbeddingClient.BatchEmbeddingResult teiRes =
                client.embedBatchWithDimension(List.of("hello"), teiId, "t1");
        assertEquals(4, teiRes.dimension());
        assertEquals("[0.5,0.6,0.7,0.8]", teiRes.vectors().getFirst());

        // 动态 Ollama 协议
        when(platformAdminClient.getRuntimeConfig(ollamaId, "t1")).thenReturn(R.ok(
                runtimeCfg(ollamaId, ModelProviderType.OLLAMA, ModelType.EMBEDDING,
                        baseUrl, "", "nomic")
        ));
        EmbeddingClient.BatchEmbeddingResult ollamaRes =
                client.embedBatchWithDimension(List.of("hello"), ollamaId, "t1");
        assertEquals(3, ollamaRes.dimension());

        // 默认模型解析异常时回退到兜底本地 Ollama
        when(platformAdminClient.getDefaultRuntimeConfigByType(ModelType.EMBEDDING.name(), "t-fail"))
                .thenThrow(new RuntimeException("admin timeout"));
        EmbeddingClient.QueryEmbeddingResult fallbackRes =
                client.embedQueryWithDimension("fallback query", null, "t-fail");
        assertEquals("[0.1,0.2,0.3]", fallbackRes.vectorLiteral());
        assertEquals(3, fallbackRes.dimension());
    }

    @Test
    void shouldHandleEmbeddingHttpFailureGracefully() {
        EmbeddingClient client = new EmbeddingClient(platformAdminClient, baseUrl + "/fail", "nomic");
        EmbeddingClient.BatchEmbeddingResult res = client.embedBatchWithDimension(List.of("x"), null, null);
        assertNull(res.dimension());
        assertNull(res.vectors().getFirst());
    }

    @Test
    void shouldRerankWithDefaultTeiDynamicV1AndBlockInternalOverrideUrl() {
        RerankClient client = new RerankClient(
                platformAdminClient, baseUrl + "/rerank", "BAAI/bge-reranker-v2-m3", ""
        );

        assertTrue(client.rerank("q", List.of(), null).isEmpty());
        assertTrue(client.rerankDynamic(null).scores().isEmpty());

        // 默认 TEI /rerank
        Map<Integer, Double> defaultScores = client.rerank("q", List.of("doc1", "doc2"), null);
        assertEquals(0.92, defaultScores.get(0), 1e-6);
        assertEquals(0.31, defaultScores.get(1), 1e-6);

        // 动态 OpenAI/Jina/SiliconFlow /v1/rerank
        UUID v1Id = UUID.randomUUID();
        when(platformAdminClient.getRuntimeConfig(v1Id, "t1")).thenReturn(R.ok(
                runtimeCfg(v1Id, ModelProviderType.OPENAI_COMPATIBLE, ModelType.RERANK,
                        baseUrl, "sk-rerank", "jina-reranker-v2")
        ));
        RerankClient.RerankResult v1Res = client.rerankDynamic(
                new RerankClient.RerankRequest("q", List.of("d1", "d2"), v1Id, "t1", null));
        assertEquals("jina-reranker-v2", v1Res.modelLabel());
        assertEquals(0.88, v1Res.scores().get(0), 1e-6);
        assertEquals(0.44, v1Res.scores().get(1), 1e-6);

        // 动态 TEI 配置（带 /v1 或无后缀归一化）
        UUID teiId = UUID.randomUUID();
        when(platformAdminClient.getRuntimeConfig(teiId, "t1")).thenReturn(R.ok(
                runtimeCfg(teiId, ModelProviderType.TEI, ModelType.RERANK,
                        baseUrl + "/", null, "bge-reranker")
        ));
        RerankClient.RerankResult teiRes = client.rerankDynamic(
                new RerankClient.RerankRequest("q", List.of("d1", "d2"), teiId, "t1", null));
        assertEquals("bge-reranker", teiRes.modelLabel());
        assertEquals(0.92, teiRes.scores().get(0), 1e-6);

        // 默认精排模型查询失败回退至 defaultRerankUrl
        when(platformAdminClient.getDefaultRuntimeConfigByType(ModelType.RERANK.name(), "t-err"))
                .thenThrow(new RuntimeException("admin error"));
        RerankClient.RerankResult fallbackRes = client.rerankDynamic(
                new RerankClient.RerankRequest("q", List.of("d1"), null, "t-err", null));
        assertNotNull(fallbackRes.scores().get(0));

        // 自定义覆盖地址传内网/回环必须被 SSRF 拦截
        assertThrows(BusinessException.class, () -> client.rerank("q", List.of("d1"), "http://127.0.0.1:9999/rerank"));
    }
}
