package com.cudx.agent.runtime.tool;

import com.cudx.agent.common.api.ApiResponse;
import com.cudx.agent.common.dto.CitationItem;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 检索微服务（{@code cudx-retrieval-service}）内部调用客户端。
 * <p>
 * 通过 Nacos 服务发现与 LoadBalanced {@link RestClient} 调用知识库 Hybrid RAG、
 * 自托管 SearXNG 联网搜索及 Crawl4AI / Jsoup 网页正文抓取接口。
 */
@Service
public class RetrievalToolClient {

    private final RestClient retrievalClient;

    public RetrievalToolClient(RestClient.Builder loadBalancedRestClientBuilder) {
        this.retrievalClient = loadBalancedRestClientBuilder.baseUrl("http://cudx-retrieval-service").build();
    }

    /**
     * 调用本地文档 Hybrid RAG 混合检索。
     */
    public List<CitationItem> searchDocs(String query, List<UUID> kbIds, List<UUID> docIds, UUID sessionId, int topK) {
        Map<String, Object> body = new HashMap<>();
        body.put("query", query);
        body.put("topK", topK);
        if (kbIds != null && !kbIds.isEmpty()) body.put("kbIds", kbIds);
        if (docIds != null && !docIds.isEmpty()) body.put("docIds", docIds);
        if (sessionId != null) body.put("sessionId", sessionId);

        ApiResponse<List<CitationItem>> resp = retrievalClient.post()
                .uri("/api/v1/search/docs")
                .body(body)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return resp != null && resp.data() != null ? resp.data() : List.of();
    }

    /**
     * 调用自托管 SearXNG 联网搜索。
     */
    public List<CitationItem> searchWeb(String query, int maxResults) {
        ApiResponse<List<CitationItem>> resp = retrievalClient.post()
                .uri("/api/v1/search/web")
                .body(Map.of("query", query, "maxResults", maxResults))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return resp != null && resp.data() != null ? resp.data() : List.of();
    }

    /**
     * 抓取并清洗指定网页正文。
     */
    public Map<String, Object> fetchWeb(String url, int maxChars) {
        ApiResponse<Map<String, Object>> resp = retrievalClient.post()
                .uri("/api/v1/search/fetch")
                .body(Map.of("url", url, "maxChars", maxChars))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return resp != null && resp.data() != null ? resp.data() : Map.of();
    }
}
