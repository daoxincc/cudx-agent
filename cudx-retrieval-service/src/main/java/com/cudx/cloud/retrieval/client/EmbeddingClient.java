package com.cudx.cloud.retrieval.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 文本向量化（Embedding）客户端。
 * <p>
 * 默认对接本地 Ollama {@code /api/embed} 接口（默认模型 {@code nomic-embed-text:latest}）：
 * <ul>
 *     <li>文档入库支持<b>批量向量化（Batch Embed）</b>，单次 HTTP 请求处理多段切片，大幅提升入库速度；</li>
 *     <li>查询检索内置轻量 LRU 向量缓存，避免重复查询反复往返 Ollama；</li>
 *     <li>若本地向量服务暂不可达，安全降级返回 {@code null}，保证全文/三元组检索仍可用。</li>
 * </ul>
 */
@Slf4j
@Service
public class EmbeddingClient {

    private static final int BATCH_SIZE = 16;
    private static final int CACHE_CAPACITY = 256;

    private final RestClient restClient;
    private final String ollamaBaseUrl;
    private final String embeddingModel;

    /** 轻量线程安全 LRU 缓存，加速高频检索测试与重复问句 */
    private final Map<String, String> queryEmbeddingCache = Collections.synchronizedMap(
            new LinkedHashMap<>(CACHE_CAPACITY, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > CACHE_CAPACITY;
                }
            }
    );

    /**
     * 构造文本向量化客户端。
     *
     * @param ollamaBaseUrl  本地 Ollama 服务基础地址
     * @param embeddingModel 向量化模型名称
     */
    public EmbeddingClient(
            @Value("${cudx.retrieval.ollama-base-url:http://127.0.0.1:11434}") String ollamaBaseUrl,
            @Value("${cudx.retrieval.embedding-model:nomic-embed-text:latest}") String embeddingModel) {
        this.restClient = RestClient.create();
        this.ollamaBaseUrl = ollamaBaseUrl.endsWith("/") ? ollamaBaseUrl.substring(0, ollamaBaseUrl.length() - 1) : ollamaBaseUrl;
        this.embeddingModel = embeddingModel;
    }

    /**
     * 为单段查询文本计算向量并转换为 PostgreSQL {@code vector} 字面量（带 LRU 缓存）。
     *
     * @param text 待向量化文本
     * @return pgvector 字面量；异常或空文本时返回 {@code null}
     */
    public String embedToPgVectorLiteral(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String key = text.length() > 2000 ? text.substring(0, 2000) : text;
        String cached = queryEmbeddingCache.get(key);
        if (cached != null) {
            return cached;
        }
        List<String> batch = embedBatchToPgVectorLiterals(List.of(key));
        String vec = batch.isEmpty() ? null : batch.getFirst();
        if (vec != null) {
            queryEmbeddingCache.put(key, vec);
        }
        return vec;
    }

    /**
     * 批量为多段切片计算向量（按 {@value #BATCH_SIZE} 条分批调用 Ollama {@code /api/embed}）。
     *
     * @param texts 切片文本列表
     * @return 与入参等长的 pgvector 字面量列表（失败项为 {@code null}）
     */
    @SuppressWarnings("unchecked")
    public List<String> embedBatchToPgVectorLiterals(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<String> results = new ArrayList<>(Collections.nCopies(texts.size(), null));
        for (int start = 0; start < texts.size(); start += BATCH_SIZE) {
            int end = Math.min(texts.size(), start + BATCH_SIZE);
            List<String> batchInputs = texts.subList(start, end).stream()
                    .map(t -> t == null ? "" : (t.length() > 4000 ? t.substring(0, 4000) : t))
                    .toList();
            try {
                Map<String, Object> body = Map.of(
                        "model", embeddingModel,
                        "input", batchInputs
                );
                Map<String, Object> resp = restClient.post()
                        .uri(ollamaBaseUrl + "/api/embed")
                        .body(body)
                        .retrieve()
                        .body(Map.class);
                if (resp != null && resp.get("embeddings") instanceof List<?> embeddings) {
                    for (int i = 0; i < Math.min(embeddings.size(), batchInputs.size()); i++) {
                        if (embeddings.get(i) instanceof List<?> vec && !vec.isEmpty()) {
                            String literal = "[" + vec.stream().map(String::valueOf).collect(Collectors.joining(",")) + "]";
                            results.set(start + i, literal);
                        }
                    }
                }
            } catch (Exception ex) {
                log.warn("Batch embedding failed for model {} (batch {}-{}): {}",
                        embeddingModel, start, end, ex.getMessage());
                // 若向量服务本身不可达，后续批次直接跳过以缩短失败耗时
                break;
            }
        }
        return results;
    }
}
