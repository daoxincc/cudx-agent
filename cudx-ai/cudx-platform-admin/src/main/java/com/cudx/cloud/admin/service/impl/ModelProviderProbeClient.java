package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.enums.ProviderHealthStatus;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.security.UrlSafetyValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 模型供应商远程探活与模型清单发现客户端。
 * <p>
 * 封装 OpenAI 兼容协议、Ollama 与 TEI 服务的探活路径推导、远程模型清单拉取、
 * 响应体解析以及模型用途与能力（工具调用 / 深度思考）启发式判定逻辑。
 */
final class ModelProviderProbeClient {

    private static final Logger log = LoggerFactory.getLogger(ModelProviderProbeClient.class);

    private final RestClient restClient;
    private final String secretMasterKey;

    /**
     * 构造方法，注入出站 HTTP 客户端与凭据解密主密钥。
     *
     * @param restClient      安全出站 RestClient
     * @param secretMasterKey 凭据静态加密主密钥
     */
    ModelProviderProbeClient(RestClient restClient, String secretMasterKey) {
        this.restClient = restClient;
        this.secretMasterKey = secretMasterKey;
    }

    /**
     * 规范化并校验可选自定义健康检查相对路径（防路径穿越与绝对 URL 注入）。
     *
     * @param rawPath 原始健康检查路径
     * @return 规范化后的相对路径，未配置时返回 {@code null}
     */
    static String normalizeHealthCheckPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        String trimmed = rawPath.trim();
        if (trimmed.contains("://") || trimmed.startsWith("//") || trimmed.contains("..")
                || trimmed.contains(" ") || trimmed.contains("\r") || trimmed.contains("\n")) {
            // 自定义探活路径必须为合法相对路径，例如 /health 或 /v1/models
            throw BusinessException.of(PlatformAdminErrorCode.PROVIDER_HEALTH_PATH_INVALID);
        }
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    /**
     * 对指定模型供应商发起轻量连通性探活。
     *
     * @param provider 模型供应商实体
     * @return 探活结果（含可达状态、健康枚举名、耗时与提示信息）
     */
    ModelAdminService.ProviderHealthResult probeProvider(ModelProviderEntity provider) {
        String baseUrl = provider.getBaseUrl().trim();
        UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
        String normalized = stripTrailingSlash(baseUrl);
        String probeUrl = resolveProbeUrl(normalized, provider.getProviderType(), provider.getHealthCheckPath());
        String plainApiKey = SecretCryptoUtil.decrypt(provider.getApiKey(), secretMasterKey);

        long start = System.currentTimeMillis();
        boolean reachable = false;
        String message;
        try {
            RestClient.RequestHeadersSpec<?> req = restClient.get().uri(probeUrl);
            if (plainApiKey != null && !plainApiKey.isBlank()) {
                req = req.header(HttpHeaders.AUTHORIZATION, "Bearer " + plainApiKey);
            }
            req.retrieve().toBodilessEntity();
            reachable = true;
            message = "连接正常";
        } catch (Exception ex) {
            log.warn("模型供应商连通性探活失败: providerId={}, url={}, reason={}",
                    provider.getId(), probeUrl, ex.getMessage());
            message = "连接失败: " + ex.getMessage();
        }
        long latencyMs = System.currentTimeMillis() - start;
        String healthStatus = reachable ? ProviderHealthStatus.UP.name() : ProviderHealthStatus.DOWN.name();
        return new ModelAdminService.ProviderHealthResult(reachable, healthStatus, latencyMs, message);
    }

    /**
     * 调用本地 Ollama {@code /api/tags} 接口拉取并解析本地可用模型清单。
     *
     * @param provider 本地 Ollama 模型供应商实体
     * @return 按模型名称去重后的远程模型项映射
     */
    @SuppressWarnings("unchecked")
    Map<String, ModelAdminService.RemoteModelItem> fetchOllamaModels(ModelProviderEntity provider) {
        String baseUrl = provider.getBaseUrl().trim();
        UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
        String normalized = stripTrailingSlash(baseUrl);
        Map<String, Object> response = restClient.get()
                .uri(normalized + "/api/tags")
                .retrieve()
                .body(Map.class);
        // 与预览共用名称规范化、去重和能力判定，仅接受本地协议的模型列表。
        return response != null && response.get("models") instanceof List<?>
                ? parseRemoteModels(ModelProviderType.OLLAMA.name(), response, Set.of())
                : Map.of();
    }

    /**
     * 拉取指定供应商远程可用的模型列表（同时支持 OpenAI 兼容协议、Ollama 与 TEI），
     * 并结合已入库模型名称集合标记 {@code imported} 状态后排序返回。
     *
     * @param provider      模型供应商实体
     * @param existingNames 当前供应商下已入库的模型名称集合
     * @return 排序后的远程模型项列表
     */
    @SuppressWarnings("unchecked")
    List<ModelAdminService.RemoteModelItem> fetchRemoteModels(
            ModelProviderEntity provider,
            Set<String> existingNames
    ) {
        if (provider.getBaseUrl() == null || provider.getBaseUrl().isBlank()) {
            // 模型供应商未配置服务地址
            throw BusinessException.of(PlatformAdminErrorCode.PROVIDER_BASE_URL_MISSING);
        }
        String baseUrl = provider.getBaseUrl().trim();
        UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
        String normalized = stripTrailingSlash(baseUrl);
        String endpointUrl = resolveModelsUrl(normalized, provider.getProviderType());
        String plainApiKey = SecretCryptoUtil.decrypt(provider.getApiKey(), secretMasterKey);

        Map<String, Object> response;
        try {
            RestClient.RequestHeadersSpec<?> req = restClient.get().uri(endpointUrl);
            if (plainApiKey != null && !plainApiKey.isBlank()) {
                req = req.header(HttpHeaders.AUTHORIZATION, "Bearer " + plainApiKey);
            }
            response = req.retrieve().body(Map.class);
        } catch (Exception ex) {
            log.warn("拉取模型供应商远程模型列表失败: providerId={}, url={}, reason={}",
                    provider.getId(), endpointUrl, ex.getMessage());
            // 拉取远程模型列表失败：{0}
            throw BusinessException.of(PlatformAdminErrorCode.REMOTE_MODEL_LIST_FETCH_FAILED, ex.getMessage());
        }

        Map<String, ModelAdminService.RemoteModelItem> deduped =
                parseRemoteModels(provider.getProviderType(), response, existingNames);
        return deduped.values().stream()
                .sorted(Comparator.comparing(ModelAdminService.RemoteModelItem::imported)
                        .thenComparing(ModelAdminService.RemoteModelItem::modelName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /**
     * 去除基础地址末尾的斜杠。
     *
     * @param baseUrl 原始基础地址
     * @return 去除末尾斜杠后的地址
     */
    private String stripTrailingSlash(String baseUrl) {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /**
     * 根据供应商协议类型与可选自定义探活路径构造轻量探活地址。
     *
     * @param normalizedBaseUrl 去除末尾斜杠的基础地址
     * @param providerType      供应商协议类型
     * @param customHealthPath  可选自定义健康检查路径
     * @return 完整探活请求 URL
     */
    private String resolveProbeUrl(String normalizedBaseUrl, String providerType, String customHealthPath) {
        String normalizedCustom = normalizeHealthCheckPath(customHealthPath);
        if (normalizedCustom != null) {
            String root = ModelProviderType.TEI.name().equalsIgnoreCase(providerType)
                    ? stripTeiEndpointSuffix(normalizedBaseUrl)
                    : normalizedBaseUrl;
            return root + normalizedCustom;
        }
        if (ModelProviderType.TEI.name().equalsIgnoreCase(providerType)) {
            return stripTeiEndpointSuffix(normalizedBaseUrl) + "/health";
        }
        if (ModelProviderType.OLLAMA.name().equalsIgnoreCase(providerType)) {
            return normalizedBaseUrl + "/api/tags";
        }
        if (normalizedBaseUrl.endsWith("/v1")) {
            return normalizedBaseUrl + "/models";
        }
        return normalizedBaseUrl + "/v1/models";
    }

    /**
     * 根据供应商协议类型构造远程模型清单查询地址。
     *
     * @param normalizedBaseUrl 去除末尾斜杠的基础地址
     * @param providerType      供应商协议类型
     * @return 远程模型清单查询 URL
     */
    private String resolveModelsUrl(String normalizedBaseUrl, String providerType) {
        if (ModelProviderType.TEI.name().equalsIgnoreCase(providerType)) {
            return stripTeiEndpointSuffix(normalizedBaseUrl) + "/info";
        }
        return resolveProbeUrl(normalizedBaseUrl, providerType, null);
    }

    /**
     * 去除 TEI 服务基础地址尾部冗余的 {@code /rerank}、{@code /v1/rerank} 或 {@code /embed} 路径，
     * 便于拼接 {@code /health} 与 {@code /info}。
     *
     * @param normalizedBaseUrl 去除末尾斜杠的基础地址
     * @return 去除端点后缀后的服务根地址
     */
    private String stripTeiEndpointSuffix(String normalizedBaseUrl) {
        for (String suffix : List.of("/v1/rerank", "/rerank", "/embed")) {
            if (normalizedBaseUrl.endsWith(suffix)) {
                return normalizedBaseUrl.substring(0, normalizedBaseUrl.length() - suffix.length());
            }
        }
        return normalizedBaseUrl;
    }

    /**
     * 解析远程供应商返回的模型清单，兼容 OpenAI {@code data[]}、Ollama {@code models[]} 与 TEI {@code /info} 结构。
     *
     * @param providerType  供应商协议类型
     * @param response      远程接口返回的 JSON 映射
     * @param existingNames 当前供应商下已入库的模型名称集合
     * @return 按模型名称去重后的远程模型项映射
     */
    private Map<String, ModelAdminService.RemoteModelItem> parseRemoteModels(
            String providerType,
            Map<String, Object> response,
            Set<String> existingNames
    ) {
        Map<String, ModelAdminService.RemoteModelItem> result = new LinkedHashMap<>();
        if (response == null) {
            return result;
        }
        if (ModelProviderType.TEI.name().equalsIgnoreCase(providerType)) {
            Object rawModelId = response.get("model_id") != null ? response.get("model_id") : response.get("id");
            if (rawModelId instanceof String idStr && !idStr.isBlank()) {
                String modelName = idStr.trim();
                String modelType = resolveTeiModelType(response, modelName);
                result.putIfAbsent(modelName, new ModelAdminService.RemoteModelItem(
                        modelName, modelName, modelType, false, false,
                        "tei", existingNames.contains(modelName)));
            }
            return result;
        }
        boolean isOllama = ModelProviderType.OLLAMA.name().equalsIgnoreCase(providerType);
        if (isOllama && response.get("models") instanceof List<?> models) {
            for (Object item : models) {
                if (item instanceof Map<?, ?> m && m.get("name") instanceof String rawName && !rawName.isBlank()) {
                    String name = rawName.trim();
                    List<String> capabilities = m.get("capabilities") instanceof List<?> caps
                            ? caps.stream().map(String::valueOf).map(String::toLowerCase).toList()
                            : List.of();
                    String lowerName = name.toLowerCase();
                    String modelType = detectModelType(lowerName, capabilities);
                    boolean supportsToolCalling = ModelType.CHAT.name().equals(modelType)
                            && (capabilities.isEmpty() || capabilities.contains("tools"));
                    boolean supportsThinking = capabilities.contains("thinking") || detectThinkingSupport(lowerName);
                    result.putIfAbsent(name, new ModelAdminService.RemoteModelItem(
                            name, name, modelType, supportsToolCalling, supportsThinking,
                            "ollama", existingNames.contains(name)));
                }
            }
            return result;
        }

        Object rawList = response.get("data") instanceof List<?> ? response.get("data") : response.get("models");
        if (rawList instanceof List<?> items) {
            for (Object item : items) {
                if (item instanceof Map<?, ?> m) {
                    Object rawId = m.get("id") != null ? m.get("id") : m.get("name");
                    if (rawId instanceof String idStr && !idStr.isBlank()) {
                        String modelName = idStr.trim();
                        String lowerName = modelName.toLowerCase();
                        String modelType = detectModelType(lowerName, List.of());
                        boolean supportsToolCalling = ModelType.CHAT.name().equals(modelType);
                        boolean supportsThinking = ModelType.CHAT.name().equals(modelType)
                                && detectThinkingSupport(lowerName);
                        String ownedBy = m.get("owned_by") != null ? String.valueOf(m.get("owned_by")) : null;
                        result.putIfAbsent(modelName, new ModelAdminService.RemoteModelItem(
                                modelName, modelName, modelType, supportsToolCalling, supportsThinking,
                                ownedBy, existingNames.contains(modelName)));
                    }
                }
            }
        }
        return result;
    }

    /**
     * 根据模型名称启发式判断是否支持深度思考推理模式。
     *
     * @param lowerName 小写规范化后的模型名称
     * @return 支持深度思考返回 {@code true}
     */
    private boolean detectThinkingSupport(String lowerName) {
        return lowerName.contains("reasoner")
                || lowerName.contains("thinking")
                || lowerName.contains("qwq")
                || lowerName.contains("deepseek-r1")
                || lowerName.startsWith("o1")
                || lowerName.startsWith("o3")
                || lowerName.startsWith("o4");
    }

    /**
     * 从 TEI 服务的 {@code /info} 元信息中识别模型用途类型（支持 {@code EMBEDDING} 与 {@code RERANK}）。
     *
     * @param info      TEI {@code /info} 响应体映射
     * @param modelName 模型名称
     * @return 识别出的模型用途类型编码
     */
    private String resolveTeiModelType(Map<String, Object> info, String modelName) {
        if (info.get("model_type") instanceof Map<?, ?> typeMap) {
            if (typeMap.containsKey("reranker") || typeMap.containsKey("classifier")) {
                return ModelType.RERANK.name();
            }
            if (typeMap.containsKey("embedding")) {
                return ModelType.EMBEDDING.name();
            }
        }
        String lowerName = modelName.toLowerCase();
        if (lowerName.contains("embed") && !lowerName.contains("rerank")) {
            return ModelType.EMBEDDING.name();
        }
        return ModelType.RERANK.name();
    }

    /**
     * 根据模型名称与 Ollama 能力列表推断模型用途类型（CHAT / EMBEDDING / RERANK）。
     *
     * @param lowerName    小写规范化后的模型名称
     * @param capabilities 模型声明的能力标识列表
     * @return 推断出的模型用途类型编码
     */
    private String detectModelType(String lowerName, List<String> capabilities) {
        if ((capabilities.contains("embedding") && !capabilities.contains("completion"))
                || lowerName.contains("embed") || lowerName.contains("bge-m3")) {
            return ModelType.EMBEDDING.name();
        }
        if (lowerName.contains("rerank")) {
            return ModelType.RERANK.name();
        }
        return ModelType.CHAT.name();
    }
}
