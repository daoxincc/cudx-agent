package com.cudx.cloud.retrieval.client;

import com.cudx.cloud.common.security.UrlSafetyValidator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 检索精排（Reranker）客户端。
 * <p>
 * 同时兼容两类主流私有化/云端 Rerank HTTP 协议：
 * <ol>
 *     <li><b>TEI（HuggingFace Text Embeddings Inference，如本地 {@code bge-reranker}）</b>：
 *         {@code POST /rerank}，请求体 {@code {"query": "...", "texts": [...]}}，返回 JSON 数组 {@code [{"index":0,"score":0.96}]}；</li>
 *     <li><b>Jina / Cohere / Xinference / SiliconFlow 兼容协议</b>：
 *         {@code POST /v1/rerank}，请求体 {@code {"model":"...","query":"...","documents":[...]}}，返回 {@code {"results":[{"index":0,"relevance_score":0.96}]}}。</li>
 * </ol>
 */
@Slf4j
@Service
public class RerankClient {

    private final RestClient restClient;
    private final String defaultRerankUrl;
    private final String defaultRerankModel;
    private final String defaultRerankApiKey;

    /**
     * 构造检索精排客户端。
     *
     * @param defaultRerankUrl    默认精排服务地址
     * @param defaultRerankModel  默认精排模型名称
     * @param defaultRerankApiKey 默认精排服务鉴权密钥（可为空）
     */
    public RerankClient(
            @Value("${cudx.retrieval.rerank-base-url:http://127.0.0.1:8082/rerank}") String defaultRerankUrl,
            @Value("${cudx.retrieval.rerank-model:BAAI/bge-reranker-v2-m3}") String defaultRerankModel,
            @Value("${cudx.retrieval.rerank-api-key:}") String defaultRerankApiKey) {
        this.restClient = RestClient.create();
        this.defaultRerankUrl = defaultRerankUrl;
        this.defaultRerankModel = defaultRerankModel;
        this.defaultRerankApiKey = defaultRerankApiKey;
    }

    /**
     * 对候选文本列表执行语义精排打分。
     *
     * @param query       用户检索问句
     * @param documents   候选切片文本列表
     * @param overrideUrl 可选的本次请求临时覆盖 Rerank URL
     * @return 候选下标 -> 精排相关度得分（0~1）的映射
     */
    @SuppressWarnings("unchecked")
    public Map<Integer, Double> rerank(String query, List<String> documents, String overrideUrl) {
        if (documents == null || documents.isEmpty()) {
            return Map.of();
        }
        boolean hasOverride = overrideUrl != null && !overrideUrl.isBlank();
        String trimmedOverride = hasOverride ? overrideUrl.trim() : null;
        boolean usingCustomOverride = hasOverride && !trimmedOverride.equals(defaultRerankUrl);
        String targetUrl = hasOverride ? trimmedOverride : defaultRerankUrl;
        if (usingCustomOverride) {
            // 严禁用户传入内网/回环/元数据地址，防止 SSRF 与内网探测
            targetUrl = UrlSafetyValidator.validateExternalUrl(targetUrl).toString();
        }
        boolean isOpenAiLikeV1 = targetUrl.contains("/v1/rerank");

        // 根据目标端点自动选择 TEI 或 Jina/Cohere 兼容请求体
        Map<String, Object> body = isOpenAiLikeV1
                ? Map.of("model", defaultRerankModel, "query", query, "documents", documents)
                : Map.of("query", query, "texts", documents, "truncate", true);

        RestClient.RequestBodySpec req = restClient.post()
                .uri(targetUrl)
                .contentType(MediaType.APPLICATION_JSON);
        // 仅在访问服务端受控默认精排地址时附加服务端 API Key，严禁向自定义地址透传密钥
        if (!usingCustomOverride && defaultRerankApiKey != null && !defaultRerankApiKey.isBlank()) {
            req = req.header("Authorization", "Bearer " + defaultRerankApiKey);
        }

        Object raw = req.body(body).retrieve().body(Object.class);
        Map<Integer, Double> scoreMap = new HashMap<>();

        if (raw instanceof List<?> list) {
            // TEI 格式: [{"index": 0, "score": 0.98}, ...]
            parseScoreEntries(list, scoreMap);
        } else if (raw instanceof Map<?, ?> map && map.get("results") instanceof List<?> results) {
            // Jina / Cohere / Xinference 格式: {"results": [{"index": 0, "relevance_score": 0.98}, ...]}
            parseScoreEntries(results, scoreMap);
        }
        return scoreMap;
    }

    /**
     * 从精排服务返回的得分条目列表中解析候选下标与相关度得分。
     *
     * @param entries  接口返回的原始得分条目列表
     * @param scoreMap 用于汇总下标到得分映射的目标 Map
     */
    private void parseScoreEntries(List<?> entries, Map<Integer, Double> scoreMap) {
        for (Object item : entries) {
            if (item instanceof Map<?, ?> m && m.get("index") instanceof Number idxNum) {
                Object scoreObj = m.get("score");
                if (scoreObj == null) {
                    scoreObj = m.get("relevance_score");
                }
                if (scoreObj instanceof Number scoreNum) {
                    scoreMap.put(idxNum.intValue(), scoreNum.doubleValue());
                }
            }
        }
    }
}
