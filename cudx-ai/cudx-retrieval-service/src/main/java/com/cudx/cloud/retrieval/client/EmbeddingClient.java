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
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 文本向量化（Embedding）客户端。
 * <p>
 * 优先按知识库绑定的 {@code embeddingModelId} 或租户默认 {@code EMBEDDING} 模型从模型控制面动态解析配置
 * （兼容 OpenAI 兼容协议 {@code /v1/embeddings} 与本地 Ollama {@code /api/embed}），
 * 同时自动探测返回向量维度以支撑局部 HNSW 索引与多模型安全隔离。
 */
@Slf4j
@Service
public class EmbeddingClient {

    private static final int CACHE_CAPACITY = 256;

    /**
     * 批量向量化结果（含向量字面量列表与自动探测到的向量维度）。
     *
     * @param vectors   与输入文本等长的向量字面量列表（失败项为 {@code null}）
     * @param dimension 探测到的向量维度（全部失败时为 {@code null}）
     */
    public record BatchEmbeddingResult(List<String> vectors, Integer dimension) {}

    /**
     * 单条查询文本向量化结果。
     *
     * @param vectorLiteral 向量字面量（失败时为 {@code null}）
     * @param dimension     探测到的向量维度（失败时为 {@code null}）
     */
    public record QueryEmbeddingResult(String vectorLiteral, Integer dimension) {}

    private record CachedModelConfig(ModelRuntimeConfig config, long expiresAt) {}

    private final RestClient restClient;
    private final PlatformAdminClient platformAdminClient;
    private final String fallbackOllamaBaseUrl;
    private final String fallbackEmbeddingModel;

    /** 动态模型配置短周期缓存，避免每次检索重复往返模型控制面 */
    private final Map<String, CachedModelConfig> modelConfigCache = new ConcurrentHashMap<>();

    /** 轻量线程安全 LRU 缓存，加速高频检索测试与重复问句 */
    private final Map<String, QueryEmbeddingResult> queryEmbeddingCache = Collections.synchronizedMap(
            new LinkedHashMap<>(CACHE_CAPACITY, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, QueryEmbeddingResult> eldest) {
                    return size() > CACHE_CAPACITY;
                }
            }
    );

    /**
     * 构造文本向量化客户端。
     *
     * @param platformAdminClient    模型控制面内部客户端
     * @param fallbackOllamaBaseUrl  兜底本地服务基础地址
     * @param fallbackEmbeddingModel 兜底向量模型名称
     */
    public EmbeddingClient(
            PlatformAdminClient platformAdminClient,
            @Value("${cudx.retrieval.ollama-base-url:http://127.0.0.1:11434}") String fallbackOllamaBaseUrl,
            @Value("${cudx.retrieval.embedding-model:nomic-embed-text:latest}") String fallbackEmbeddingModel) {
        this.restClient = SafeRestClientFactory.create(false);
        this.platformAdminClient = platformAdminClient;
        this.fallbackOllamaBaseUrl = fallbackOllamaBaseUrl.endsWith("/")
                ? fallbackOllamaBaseUrl.substring(0, fallbackOllamaBaseUrl.length() - 1)
                : fallbackOllamaBaseUrl;
        this.fallbackEmbeddingModel = fallbackEmbeddingModel;
    }

    /**
     * 兼容旧签名：使用兜底配置为单段查询文本计算向量。
     */
    public String embedToPgVectorLiteral(String text) {
        return embedToPgVectorLiteral(text, null, null);
    }

    /**
     * 按指定或默认向量模型为单段查询文本计算向量并转换为向量字面量（带 LRU 缓存）。
     *
     * @param text             待向量化文本
     * @param embeddingModelId 知识库绑定的向量模型 ID（可为空）
     * @param tenantId         租户标识（可为空）
     * @return 向量字面量；异常或空文本时返回 {@code null}
     */
    public String embedToPgVectorLiteral(String text, UUID embeddingModelId, String tenantId) {
        QueryEmbeddingResult result = embedQueryWithDimension(text, embeddingModelId, tenantId);
        return result != null ? result.vectorLiteral() : null;
    }

    /**
     * 为单段查询文本计算向量并同时返回探测到的向量维度（带 LRU 缓存）。
     *
     * @param text             待向量化文本
     * @param embeddingModelId 知识库绑定的向量模型 ID（可为空）
     * @param tenantId         租户标识（可为空）
     * @return 含向量字面量与维度的结果对象
     */
    public QueryEmbeddingResult embedQueryWithDimension(String text, UUID embeddingModelId, String tenantId) {
        if (text == null || text.isBlank()) {
            return new QueryEmbeddingResult(null, null);
        }
        String truncated = text.length() > RagConstants.EMBEDDING_QUERY_MAX_CHARS
                ? text.substring(0, RagConstants.EMBEDDING_QUERY_MAX_CHARS)
                : text;
        String cacheKey = (tenantId != null ? tenantId : "") + "|"
                + (embeddingModelId != null ? embeddingModelId : "default") + "|" + truncated;
        QueryEmbeddingResult cached = queryEmbeddingCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        BatchEmbeddingResult batch = embedBatchWithDimension(List.of(truncated), embeddingModelId, tenantId);
        String vec = batch.vectors().isEmpty() ? null : batch.vectors().getFirst();
        QueryEmbeddingResult res = new QueryEmbeddingResult(vec, batch.dimension());
        if (vec != null) {
            queryEmbeddingCache.put(cacheKey, res);
        }
        return res;
    }

    /**
     * 兼容旧签名：使用兜底配置批量计算向量。
     */
    public List<String> embedBatchToPgVectorLiterals(List<String> texts) {
        return embedBatchToPgVectorLiterals(texts, null, null);
    }

    /**
     * 按动态模型配置批量为多段切片计算向量。
     *
     * @param texts            切片文本列表
     * @param embeddingModelId 知识库绑定的向量模型 ID（可为空）
     * @param tenantId         租户标识
     * @return 与入参等长的向量字面量列表（失败项为 {@code null}）
     */
    public List<String> embedBatchToPgVectorLiterals(List<String> texts, UUID embeddingModelId, String tenantId) {
        return embedBatchWithDimension(texts, embeddingModelId, tenantId).vectors();
    }

    /**
     * 按动态模型配置批量计算向量，并返回探测到的向量维度。
     *
     * @param texts            待向量化文本列表
     * @param embeddingModelId 知识库绑定的向量模型 ID（可为空）
     * @param tenantId         租户标识
     * @return 含向量列表与维度的批量结果对象
     */
    public BatchEmbeddingResult embedBatchWithDimension(List<String> texts, UUID embeddingModelId, String tenantId) {
        if (texts == null || texts.isEmpty()) {
            return new BatchEmbeddingResult(List.of(), null);
        }
        ModelRuntimeConfig runtimeConfig = resolveEmbeddingConfig(embeddingModelId, tenantId);
        List<String> results = new ArrayList<>(Collections.nCopies(texts.size(), null));
        Integer detectedDim = null;
        for (int start = 0; start < texts.size(); start += RagConstants.EMBEDDING_BATCH_SIZE) {
            int end = Math.min(texts.size(), start + RagConstants.EMBEDDING_BATCH_SIZE);
            List<String> batchInputs = texts.subList(start, end).stream()
                    .map(t -> t == null ? "" : (t.length() > RagConstants.EMBEDDING_MAX_INPUT_CHARS
                            ? t.substring(0, RagConstants.EMBEDDING_MAX_INPUT_CHARS)
                            : t))
                    .toList();
            try {
                BatchEmbeddingResult batchRes = runtimeConfig != null
                        ? invokeDynamicEmbedding(runtimeConfig, batchInputs)
                        : invokeOllamaEmbedding(fallbackOllamaBaseUrl, fallbackEmbeddingModel, batchInputs);
                if (detectedDim == null && batchRes.dimension() != null) {
                    detectedDim = batchRes.dimension();
                }
                List<String> batchVectors = batchRes.vectors();
                for (int i = 0; i < Math.min(batchVectors.size(), batchInputs.size()); i++) {
                    results.set(start + i, batchVectors.get(i));
                }
            } catch (Exception ex) {
                String modelLabel = runtimeConfig != null ? runtimeConfig.modelName() : fallbackEmbeddingModel;
                log.warn("批量向量化失败: model={}, batch={}-{}, reason={}",
                        modelLabel, start, end, ex.getMessage());
                break;
            }
        }
        return new BatchEmbeddingResult(results, detectedDim);
    }

    /**
     * 从模型控制面解析当前租户生效的向量模型配置（带 60 秒本地缓存）。
     *
     * @param embeddingModelId 知识库绑定的向量模型 ID（可为空）
     * @param tenantId         租户标识
     * @return 生效的模型运行时配置；未配置或解析失败时返回 {@code null}
     */
    private ModelRuntimeConfig resolveEmbeddingConfig(UUID embeddingModelId, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return null;
        }
        String key = tenantId + ":" + (embeddingModelId != null ? embeddingModelId : "DEFAULT_EMBEDDING");
        CachedModelConfig cached = modelConfigCache.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiresAt() > now) {
            return cached.config();
        }
        try {
            R<ModelRuntimeConfig> resp = embeddingModelId != null
                    ? platformAdminClient.getRuntimeConfig(embeddingModelId, tenantId)
                    : platformAdminClient.getDefaultRuntimeConfigByType(ModelType.EMBEDDING.name(), tenantId);
            ModelRuntimeConfig cfg = resp != null ? resp.data() : null;
            modelConfigCache.put(key, new CachedModelConfig(cfg, now + RagConstants.MODEL_CONFIG_CACHE_TTL_MS));
            return cfg;
        } catch (Exception ex) {
            log.debug("动态解析向量模型失败，将回退至默认向量服务: tenantId={}, modelId={}, reason={}",
                    tenantId, embeddingModelId, ex.getMessage());
            modelConfigCache.put(key, new CachedModelConfig(null, now + RagConstants.MODEL_CONFIG_FAIL_CACHE_TTL_MS));
            return null;
        }
    }

    /**
     * 根据动态模型协议类型分发至 OpenAI 兼容、本地 Ollama 或 TEI 向量接口。
     *
     * @param cfg         生效的模型运行时配置
     * @param batchInputs 当前批次的待向量化文本列表
     * @return 批量向量化结果（含向量字面量列表与维度）
     */
    private BatchEmbeddingResult invokeDynamicEmbedding(ModelRuntimeConfig cfg, List<String> batchInputs) {
        String baseUrl = cfg.baseUrl() != null ? cfg.baseUrl().trim() : "";
        UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (cfg.providerType() == ModelProviderType.OLLAMA) {
            return invokeOllamaEmbedding(normalized, cfg.modelName(), batchInputs);
        }
        if (cfg.providerType() == ModelProviderType.TEI) {
            return invokeTeiEmbedding(normalized, cfg.apiKey(), batchInputs);
        }
        return invokeOpenAiEmbedding(normalized, cfg.apiKey(), cfg.modelName(), batchInputs);
    }

    /**
     * 调用 TEI {@code /embed} 批量向量化接口。
     *
     * @param baseUrl     TEI 服务基础地址
     * @param apiKey      鉴权密钥（可为空）
     * @param batchInputs 当前批次的待向量化文本列表
     * @return 批量向量化结果（含向量字面量列表与维度）
     */
    private BatchEmbeddingResult invokeTeiEmbedding(String baseUrl, String apiKey, List<String> batchInputs) {
        String endpoint = baseUrl.endsWith("/embed") ? baseUrl : baseUrl + "/embed";
        RestClient.RequestBodySpec req = restClient.post().uri(endpoint);
        if (apiKey != null && !apiKey.isBlank()) {
            req = req.header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
        }
        List<?> resp = req.body(Map.of("inputs", batchInputs, "truncate", true))
                .retrieve()
                .body(List.class);
        List<String> out = new ArrayList<>(Collections.nCopies(batchInputs.size(), null));
        Integer dim = null;
        if (resp != null) {
            for (int i = 0; i < Math.min(resp.size(), batchInputs.size()); i++) {
                if (resp.get(i) instanceof List<?> vec && !vec.isEmpty()) {
                    if (dim == null) {
                        dim = vec.size();
                    }
                    out.set(i, toVectorLiteral(vec));
                }
            }
        }
        return new BatchEmbeddingResult(out, dim);
    }

    /**
     * 调用本地 Ollama {@code /api/embed} 批量接口。
     *
     * @param baseUrl     Ollama 服务基础地址
     * @param modelName   向量模型名称
     * @param batchInputs 当前批次的待向量化文本列表
     * @return 批量向量化结果（含向量字面量列表与维度）
     */
    @SuppressWarnings("unchecked")
    private BatchEmbeddingResult invokeOllamaEmbedding(String baseUrl, String modelName, List<String> batchInputs) {
        Map<String, Object> body = Map.of("model", modelName, "input", batchInputs);
        Map<String, Object> resp = restClient.post()
                .uri(baseUrl + "/api/embed")
                .body(body)
                .retrieve()
                .body(Map.class);
        List<String> out = new ArrayList<>(Collections.nCopies(batchInputs.size(), null));
        Integer dim = null;
        if (resp != null && resp.get("embeddings") instanceof List<?> embeddings) {
            for (int i = 0; i < Math.min(embeddings.size(), batchInputs.size()); i++) {
                if (embeddings.get(i) instanceof List<?> vec && !vec.isEmpty()) {
                    if (dim == null) {
                        dim = vec.size();
                    }
                    out.set(i, toVectorLiteral(vec));
                }
            }
        }
        return new BatchEmbeddingResult(out, dim);
    }

    /**
     * 调用 OpenAI 兼容 {@code /v1/embeddings} 批量接口。
     *
     * @param baseUrl     OpenAI 兼容服务基础地址
     * @param apiKey      鉴权密钥（可为空）
     * @param modelName   向量模型名称
     * @param batchInputs 当前批次的待向量化文本列表
     * @return 批量向量化结果（含向量字面量列表与维度）
     */
    @SuppressWarnings("unchecked")
    private BatchEmbeddingResult invokeOpenAiEmbedding(String baseUrl, String apiKey, String modelName, List<String> batchInputs) {
        String endpoint = baseUrl.endsWith("/v1") ? baseUrl + "/embeddings" : baseUrl + "/v1/embeddings";
        RestClient.RequestBodySpec req = restClient.post().uri(endpoint);
        if (apiKey != null && !apiKey.isBlank()) {
            req = req.header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
        }
        Map<String, Object> resp = req.body(Map.of("model", modelName, "input", batchInputs))
                .retrieve()
                .body(Map.class);
        List<String> out = new ArrayList<>(Collections.nCopies(batchInputs.size(), null));
        Integer dim = null;
        if (resp != null && resp.get("data") instanceof List<?> dataList) {
            for (int i = 0; i < dataList.size(); i++) {
                if (dataList.get(i) instanceof Map<?, ?> item && item.get("embedding") instanceof List<?> vec && !vec.isEmpty()) {
                    if (dim == null) {
                        dim = vec.size();
                    }
                    int idx = item.get("index") instanceof Number n ? n.intValue() : i;
                    if (idx >= 0 && idx < out.size()) {
                        out.set(idx, toVectorLiteral(vec));
                    }
                }
            }
        }
        return new BatchEmbeddingResult(out, dim);
    }

    /**
     * 将数值向量列表序列化为向量字面量字符串。
     *
     * @param vec 原始数值向量列表
     * @return 方括号逗号分隔的向量字面量字符串
     */
    private String toVectorLiteral(List<?> vec) {
        return "[" + vec.stream().map(String::valueOf).collect(Collectors.joining(",")) + "]";
    }
}
