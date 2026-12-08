package com.cudx.agent.retrieval.rag;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 文本向量化（Embedding）客户端。
 * <p>
 * 默认对接本地 Ollama {@code /api/embed} 接口（默认使用 {@code nomic-embed-text:latest}），
 * 生成可直接写入 PostgreSQL {@code pgvector} 列的向量字符串。若本地向量服务暂不可用，
 * 会记录告警并安全降级返回 {@code null}，保证关键词与三元组混合检索仍可正常工作。
 */
@Slf4j
@Service
public class EmbeddingClient {

    private final RestClient restClient;
    private final String ollamaBaseUrl;
    private final String embeddingModel;

    public EmbeddingClient(
            @Value("${cudx.retrieval.ollama-base-url:http://localhost:11434}") String ollamaBaseUrl,
            @Value("${cudx.retrieval.embedding-model:nomic-embed-text:latest}") String embeddingModel) {
        this.restClient = RestClient.create();
        this.ollamaBaseUrl = ollamaBaseUrl.endsWith("/") ? ollamaBaseUrl.substring(0, ollamaBaseUrl.length() - 1) : ollamaBaseUrl;
        this.embeddingModel = embeddingModel;
    }

    /**
     * 为单段文本计算向量并转换为 PostgreSQL {@code vector} 字面量（如 {@code [0.12,-0.04,...]}）。
     *
     * @param text 待向量化文本
     * @return pgvector 字面量；当文本为空或向量服务异常时返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    public String embedToPgVectorLiteral(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> body = Map.of(
                    "model", embeddingModel,
                    "input", text.length() > 4000 ? text.substring(0, 4000) : text
            );
            Map<String, Object> resp = restClient.post()
                    .uri(ollamaBaseUrl + "/api/embed")
                    .body(body)
                    .retrieve()
                    .body(Map.class);
            if (resp != null && resp.get("embeddings") instanceof List<?> embeddings && !embeddings.isEmpty()) {
                Object first = embeddings.getFirst();
                if (first instanceof List<?> vec && !vec.isEmpty()) {
                    return "[" + vec.stream().map(String::valueOf).collect(Collectors.joining(",")) + "]";
                }
            }
        } catch (Exception ex) {
            log.warn("Embedding calculation failed for model {} (fallback to keyword/trigram retrieval): {}",
                    embeddingModel, ex.getMessage());
        }
        return null;
    }
}
