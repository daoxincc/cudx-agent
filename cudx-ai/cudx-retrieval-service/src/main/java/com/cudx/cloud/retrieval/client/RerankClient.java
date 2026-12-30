package com.cudx.cloud.retrieval.client;

import com.cudx.cloud.api.admin.client.PlatformAdminClient;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.SafeRestClientFactory;
import com.cudx.cloud.common.security.UrlSafetyValidator;
import com.cudx.cloud.retrieval.constant.RagConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 检索精排（Reranker）客户端。
 * <p>
 * 优先按知识库绑定的 {@code rerankModelId} 或租户默认 {@code RERANK} 模型从模型控制面动态解析配置，
 * 同时兼容两类主流精排 HTTP 协议（TEI {@code /rerank} 与 Jina / Cohere / Xinference / SiliconFlow {@code /v1/rerank}），
 * 并保留可选临时地址覆盖与安全 SSRF 校验。
 */
@Slf4j
@Service
public class RerankClient {

    /**
     * 动态精排请求参数封装（控制方法参数数量 ≤ 4）。
     *
     * @param query         用户检索问句
     * @param documents     候选切片文本列表
     * @param rerankModelId 知识库绑定的精排模型 ID（可为空）
     * @param tenantId      租户标识（可为空）
     * @param overrideUrl   可选的临时覆盖精排服务地址（可为空）
     */
    public record RerankRequest(
            String query,
            List<String> documents,
            UUID rerankModelId,
            String tenantId,
            String overrideUrl
    ) {}

    /**
     * 精排执行结果（含得分映射与实际生效的模型/来源说明）。
     *
     * @param scores     候选下标 -> 精排相关度得分（0~1）的映射
     * @param modelLabel 生效的模型名称或服务端点描述
     */
    public record RerankResult(Map<Integer, Double> scores, String modelLabel) {}

    private record CachedModelConfig(ModelRuntimeConfig config, long expiresAt) {}

    private final RestClient controlledRestClient;
    private final RestClient strictExternalRestClient;
    private final PlatformAdminClient platformAdminClient;
    private final String defaultRerankUrl;
    private final String defaultRerankModel;
    private final String defaultRerankApiKey;

    /** 动态精排模型配置短周期缓存 */
    private final Map<String, CachedModelConfig> modelConfigCache = new ConcurrentHashMap<>();

    /**
     * 构造检索精排客户端。
     *
     * @param platformAdminClient 模型控制面内部客户端
     * @param defaultRerankUrl    默认精排服务地址
     * @param defaultRerankModel  默认精排模型名称
     * @param defaultRerankApiKey 默认精排服务鉴权密钥（可为空）
     */
    public RerankClient(
            PlatformAdminClient platformAdminClient,
            @Value("${cudx.retrieval.rerank-base-url:http://127.0.0.1:8082/rerank}") String defaultRerankUrl,
            @Value("${cudx.retrieval.rerank-model:BAAI/bge-reranker-v2-m3}") String defaultRerankModel,
            @Value("${cudx.retrieval.rerank-api-key:}") String defaultRerankApiKey) {
        this.controlledRestClient = SafeRestClientFactory.create(false);
        this.strictExternalRestClient = SafeRestClientFactory.create(true);
        this.platformAdminClient = platformAdminClient;
        this.defaultRerankUrl = defaultRerankUrl;
        this.defaultRerankModel = defaultRerankModel;
        this.defaultRerankApiKey = defaultRerankApiKey;
    }

    /**
     * 兼容旧签名：对候选文本列表执行语义精排打分。
     *
     * @param query       用户检索问句
     * @param documents   候选切片文本列表
     * @param overrideUrl 可选临时覆盖地址
     * @return 候选下标 -> 精排得分映射
     */
    public Map<Integer, Double> rerank(String query, List<String> documents, String overrideUrl) {
        return rerankDynamic(new RerankRequest(query, documents, null, null, overrideUrl)).scores();
    }

    /**
     * 执行动态模型路由的语义精排打分。
     *
     * @param req 精排请求参数
     * @return 精排得分映射与生效模型说明
     */
    public RerankResult rerankDynamic(RerankRequest req) {
        if (req == null || req.documents() == null || req.documents().isEmpty()) {
            return new RerankResult(Map.of(), "");
        }
        boolean hasOverride = req.overrideUrl() != null && !req.overrideUrl().isBlank();
        String trimmedOverride = hasOverride ? req.overrideUrl().trim() : null;
        boolean usingCustomOverride = hasOverride && !trimmedOverride.equals(defaultRerankUrl);

        String targetUrl;
        String targetModel;
        String targetApiKey = null;
        String modelLabel;
        ModelProviderType targetProviderType = null;

        if (usingCustomOverride) {
            // 严禁用户传入内网/回环/元数据地址，防止 SSRF 与内网探测，且绝不透传服务端 API Key
            targetUrl = UrlSafetyValidator.validateExternalUrl(trimmedOverride).toString();
            targetModel = defaultRerankModel;
            modelLabel = "自定义精排端点";
        } else {
            ModelRuntimeConfig runtimeCfg = resolveRerankConfig(req.rerankModelId(), req.tenantId());
            if (runtimeCfg != null && runtimeCfg.baseUrl() != null && !runtimeCfg.baseUrl().isBlank()) {
                String baseUrl = runtimeCfg.baseUrl().trim();
                UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
                targetProviderType = runtimeCfg.providerType();
                targetUrl = normalizeRerankEndpoint(baseUrl, targetProviderType);
                targetModel = runtimeCfg.modelName() != null && !runtimeCfg.modelName().isBlank()
                        ? runtimeCfg.modelName()
                        : defaultRerankModel;
                targetApiKey = runtimeCfg.apiKey();
                modelLabel = targetModel;
            } else {
                targetUrl = hasOverride ? trimmedOverride : defaultRerankUrl;
                targetModel = defaultRerankModel;
                targetApiKey = defaultRerankApiKey;
                modelLabel = targetModel;
            }
        }

        boolean isTeiService = targetProviderType == ModelProviderType.TEI;
        boolean isOpenAiLikeV1 = !isTeiService
                && (targetUrl.contains("/v1/rerank") || targetUrl.contains("/rerank") && targetApiKey != null && !targetApiKey.isBlank());
        // TEI 协议强制使用 {query, texts, truncate} 请求体；其余对 /v1/rerank 走标准兼容体
        boolean useStandardV1Payload = !isTeiService
                && (targetUrl.contains("/v1/rerank") || (targetUrl.endsWith("/rerank") && targetModel != null && isOpenAiLikeV1 && !targetUrl.contains("127.0.0.1:8082")));
        Map<String, Object> body = useStandardV1Payload
                ? Map.of("model", targetModel, "query", req.query(), "documents", req.documents())
                : Map.of("query", req.query(), "texts", req.documents(), "truncate", true);

        RestClient activeClient = usingCustomOverride ? strictExternalRestClient : controlledRestClient;
        RestClient.RequestBodySpec httpReq = activeClient.post()
                .uri(targetUrl)
                .contentType(MediaType.APPLICATION_JSON);
        if (targetApiKey != null && !targetApiKey.isBlank()) {
            httpReq = httpReq.header(HttpHeaders.AUTHORIZATION, "Bearer " + targetApiKey);
        }

        Object raw = httpReq.body(body).retrieve().body(Object.class);
        Map<Integer, Double> scoreMap = new HashMap<>();
        if (raw instanceof List<?> list) {
            parseScoreEntries(list, scoreMap);
        } else if (raw instanceof Map<?, ?> map && map.get("results") instanceof List<?> results) {
            parseScoreEntries(results, scoreMap);
        }
        return new RerankResult(scoreMap, modelLabel);
    }

    /**
     * 从模型控制面解析当前知识库或租户默认精排模型配置（带短周期缓存）。
     *
     * @param rerankModelId 知识库绑定的精排模型 ID（可为空）
     * @param tenantId      租户标识
     * @return 生效的精排模型运行时配置；未配置或解析失败时返回 {@code null}
     */
    private ModelRuntimeConfig resolveRerankConfig(UUID rerankModelId, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return null;
        }
        String key = tenantId + ":" + (rerankModelId != null ? rerankModelId : "DEFAULT_RERANK");
        CachedModelConfig cached = modelConfigCache.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiresAt() > now) {
            return cached.config();
        }
        try {
            R<ModelRuntimeConfig> resp = rerankModelId != null
                    ? platformAdminClient.getRuntimeConfig(rerankModelId, tenantId)
                    : platformAdminClient.getDefaultRuntimeConfigByType(ModelType.RERANK.name(), tenantId);
            ModelRuntimeConfig cfg = resp != null ? resp.data() : null;
            modelConfigCache.put(key, new CachedModelConfig(cfg, now + RagConstants.MODEL_CONFIG_CACHE_TTL_MS));
            return cfg;
        } catch (Exception ex) {
            log.debug("动态解析精排模型失败，将回退至默认精排服务: tenantId={}, modelId={}, reason={}",
                    tenantId, rerankModelId, ex.getMessage());
            modelConfigCache.put(key, new CachedModelConfig(null, now + RagConstants.MODEL_CONFIG_FAIL_CACHE_TTL_MS));
            return null;
        }
    }

    /**
     * 规范化模型控制面下发的精排服务端点路径。
     *
     * @param baseUrl      模型服务基础地址
     * @param providerType 模型提供方协议类型
     * @return 规范化后的完整精排接口地址
     */
    private String normalizeRerankEndpoint(String baseUrl, ModelProviderType providerType) {
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (normalized.endsWith("/rerank") || normalized.endsWith("/v1/rerank")) {
            return normalized;
        }
        if (providerType == ModelProviderType.TEI) {
            return normalized + "/rerank";
        }
        if (normalized.endsWith("/v1")) {
            return normalized + "/rerank";
        }
        return normalized + "/v1/rerank";
    }

    /**
     * 从精排服务返回的得分条目列表中解析候选下标与相关度得分。
     *
     * @param entries  精排响应中的条目列表
     * @param scoreMap 用于写入候选下标到相关度得分映射的目标集合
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
