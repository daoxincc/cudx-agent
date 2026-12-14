package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.dto.CitationItem;
import com.cudx.cloud.runtime.client.RetrievalHttpClient;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 检索微服务（{@code cudx-retrieval-service}）内部调用客户端。
 * <p>
 * 通过声明式 {@link RetrievalHttpClient} 调用知识库 Hybrid RAG、
 * 自托管 SearXNG 联网搜索及 Crawl4AI / Jsoup 网页正文抓取接口。
 */
@Service
public class RetrievalToolClient {

    private final RetrievalHttpClient retrievalClient;

    /**
     * 构造检索微服务内部调用客户端。
     *
     * @param retrievalClient 检索微服务声明式 HTTP 客户端
     */
    public RetrievalToolClient(RetrievalHttpClient retrievalClient) {
        this.retrievalClient = retrievalClient;
    }

    /**
     * 本地知识库与附件混合检索查询参数。
     *
     * @param query     检索关键词或自然语言问题
     * @param kbIds     限定的知识库 ID 列表
     * @param docIds    限定的文档 ID 列表
     * @param sessionId 当前会话 ID
     * @param topK      期望返回的最大结果条数
     */
    public record DocSearchQuery(
            String query,
            List<UUID> kbIds,
            List<UUID> docIds,
            UUID sessionId,
            int topK
    ) {}

    /**
     * 调用本地文档 Hybrid RAG 混合检索。
     */
    public List<CitationItem> searchDocs(DocSearchQuery req) {
        Map<String, Object> body = new HashMap<>();
        body.put("query", req.query());
        body.put("topK", req.topK());
        if (req.kbIds() != null && !req.kbIds().isEmpty()) body.put("kbIds", req.kbIds());
        if (req.docIds() != null && !req.docIds().isEmpty()) body.put("docIds", req.docIds());
        if (req.sessionId() != null) body.put("sessionId", req.sessionId());

        R<List<CitationItem>> resp = retrievalClient.searchDocs(body);
        return resp != null && resp.data() != null ? resp.data() : List.of();
    }

    /**
     * 调用自托管 SearXNG 联网搜索。
     */
    public List<CitationItem> searchWeb(String query, int maxResults) {
        R<List<CitationItem>> resp = retrievalClient.searchWeb(Map.of("query", query, "maxResults", maxResults));
        return resp != null && resp.data() != null ? resp.data() : List.of();
    }

    /**
     * 抓取并清洗指定网页正文。
     */
    public Map<String, Object> fetchWeb(String url, int maxChars) {
        R<Map<String, Object>> resp = retrievalClient.fetchWeb(Map.of("url", url, "maxChars", maxChars));
        return resp != null && resp.data() != null ? resp.data() : Map.of();
    }
}
