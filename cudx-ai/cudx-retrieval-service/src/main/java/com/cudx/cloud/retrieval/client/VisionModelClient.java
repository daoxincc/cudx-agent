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

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多模态视觉大模型（VLM）文档页面解析客户端。
 * <p>
 * 用于在 {@code AUTO} / {@code HIGH_PRECISION} 解析模式下，将含复杂表格、柱状图/折线图/流程图或扫描件的 PDF 页面图像
 * 发送至平台已配置的多模态视觉模型（兼容 OpenAI Vision {@code /v1/chat/completions} 与 Ollama {@code /api/chat}），
 * 还原高保真 Markdown 正文、结构化表格与图表语义数据摘要。
 */
@Slf4j
@Service
public class VisionModelClient {

    private static final String SYSTEM_PROMPT = """
            你是一名专业的企业级文档版面与图表解析引擎。请严格忠实于输入的 PDF 页面图像，将页面全部有效信息转换为结构化 Markdown，供知识库检索使用：
            1. 标题与正文：保留原有章节标题层级（使用 # / ## / ###）与真实阅读顺序，忽略纯装饰性页眉、页脚与页码。
            2. 表格：简单表格严格输出标准 Markdown 表格（| 列1 | 列2 |）；若存在跨行/跨列合并单元格，输出简洁规范的 HTML <table>（仅使用 <table><tr><th><td> 及 rowspan/colspan 属性）。严禁漏行、错列或编造单元格数值。
            3. 图表与配图（柱状图、折线图、饼图、架构图、流程图、截图等）：使用独立段落以「[图表：标题或类型] ...」开头，准确提取图表中可见的标题、坐标轴/图例含义、关键数值、变化趋势或节点流转关系。
            4. 严禁编造图像中不存在的内容，不要输出任何开场白、解释语或 Markdown 代码围栏包裹整页结果，直接输出结构化内容。
            """;

    private record CachedModelConfig(ModelRuntimeConfig config, long expiresAt) {}

    private final RestClient restClient;
    private final PlatformAdminClient platformAdminClient;
    private final String fallbackBaseUrl;
    private final String fallbackApiKey;
    private final String fallbackModel;
    private final Map<String, CachedModelConfig> modelConfigCache = new ConcurrentHashMap<>();

    /**
     * 构造多模态视觉模型客户端。
     *
     * @param platformAdminClient 平台模型控制面内部客户端
     * @param fallbackBaseUrl     可选兜底视觉模型服务地址（未配置时为空）
     * @param fallbackApiKey      可选兜底视觉模型密钥
     * @param fallbackModel       可选兜底视觉模型名称
     */
    public VisionModelClient(
            PlatformAdminClient platformAdminClient,
            @Value("${cudx.retrieval.vision.base-url:}") String fallbackBaseUrl,
            @Value("${cudx.retrieval.vision.api-key:}") String fallbackApiKey,
            @Value("${cudx.retrieval.vision.model:}") String fallbackModel) {
        this.restClient = SafeRestClientFactory.create(false);
        this.platformAdminClient = platformAdminClient;
        this.fallbackBaseUrl = fallbackBaseUrl != null ? fallbackBaseUrl.trim() : "";
        this.fallbackApiKey = fallbackApiKey != null ? fallbackApiKey.trim() : "";
        this.fallbackModel = fallbackModel != null ? fallbackModel.trim() : "";
    }

    /**
     * 检查当前租户与配置下是否存在可用的视觉解析模型。
     *
     * @param visionModelId 知识库可选绑定的视觉模型 ID
     * @param tenantId      租户标识
     * @return 若存在可调用的模型配置则返回 {@code true}
     */
    public boolean isAvailable(UUID visionModelId, String tenantId) {
        return resolveVisionConfig(visionModelId, tenantId) != null;
    }

    /**
     * 调用视觉大模型解析单页 PDF 渲染图像为结构化 Markdown。
     *
     * @param pngBytes      渲染后的 PNG 页面图像字节
     * @param pageNo        当前页码（1-based）
     * @param visionModelId 知识库可选绑定的视觉模型 ID（可为空）
     * @param tenantId      租户标识（可为空）
     * @return 解析成功的结构化 Markdown；无可用模型或调用异常时返回 {@link Optional#empty()}
     */
    public Optional<String> parsePdfPageImage(byte[] pngBytes, int pageNo, UUID visionModelId, String tenantId) {
        if (pngBytes == null || pngBytes.length == 0) {
            return Optional.empty();
        }
        ModelRuntimeConfig cfg = resolveVisionConfig(visionModelId, tenantId);
        if (cfg == null) {
            return Optional.empty();
        }
        String base64 = Base64.getEncoder().encodeToString(pngBytes);
        String userPrompt = "请完整解析以下第 " + pageNo + " 页 PDF 图像中的正文、所有表格与图表内容：";
        try {
            String baseUrl = cfg.baseUrl() != null ? cfg.baseUrl().trim() : "";
            UrlSafetyValidator.validateControlledEndpointUrl(baseUrl);
            String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
            String content = (cfg.providerType() == ModelProviderType.OLLAMA)
                    ? invokeOllamaVision(normalized, cfg.modelName(), userPrompt, base64)
                    : invokeOpenAiVision(cfg, normalized, userPrompt, base64);
            if (content == null || content.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(stripOuterMarkdownFence(content.trim()));
        } catch (Exception ex) {
            log.warn("视觉模型解析 PDF 第 {} 页失败，将自动降级为本地解析: model={}, reason={}",
                    pageNo, cfg.modelName(), ex.getMessage());
            return Optional.empty();
        }
    }

    /** 解析生效的视觉模型配置（优先绑定模型 -> 租户默认对话模型 -> 服务级属性兜底）。 */
    private ModelRuntimeConfig resolveVisionConfig(UUID visionModelId, String tenantId) {
        if (platformAdminClient != null && tenantId != null && !tenantId.isBlank()) {
            String key = tenantId + ":" + (visionModelId != null ? visionModelId : "DEFAULT_VISION_CHAT");
            CachedModelConfig cached = modelConfigCache.get(key);
            long now = System.currentTimeMillis();
            if (cached != null && cached.expiresAt() > now) {
                return cached.config() != null ? cached.config() : buildFallbackConfig();
            }
            try {
                R<ModelRuntimeConfig> resp = visionModelId != null
                        ? platformAdminClient.getRuntimeConfig(visionModelId, tenantId)
                        : platformAdminClient.getDefaultRuntimeConfigByType(ModelType.CHAT.name(), tenantId);
                ModelRuntimeConfig cfg = resp != null ? resp.data() : null;
                modelConfigCache.put(key, new CachedModelConfig(cfg, now + RagConstants.MODEL_CONFIG_CACHE_TTL_MS));
                if (cfg != null) {
                    return cfg;
                }
            } catch (Exception ex) {
                log.debug("动态解析视觉模型配置失败: tenantId={}, modelId={}, reason={}",
                        tenantId, visionModelId, ex.getMessage());
                modelConfigCache.put(key, new CachedModelConfig(null, now + RagConstants.MODEL_CONFIG_FAIL_CACHE_TTL_MS));
            }
        }
        return buildFallbackConfig();
    }

    /** 基于静态兜底配置构造临时模型运行时对象（未配置时返回 null）。 */
    private ModelRuntimeConfig buildFallbackConfig() {
        if (fallbackBaseUrl.isEmpty() || fallbackModel.isEmpty()) {
            return null;
        }
        return new ModelRuntimeConfig(
                null, null, "vision-fallback", ModelProviderType.OPENAI_COMPATIBLE,
                fallbackBaseUrl, fallbackApiKey, fallbackModel, fallbackModel,
                ModelType.CHAT, false, false, 32768, Map.of()
        );
    }

    /** 调用 OpenAI 兼容多模态 {@code /v1/chat/completions} 接口。 */
    @SuppressWarnings("unchecked")
    private String invokeOpenAiVision(ModelRuntimeConfig cfg, String baseUrl, String userPrompt, String base64Png) {
        String endpoint = baseUrl.endsWith("/v1") ? baseUrl + "/chat/completions" : baseUrl + "/v1/chat/completions";
        RestClient.RequestBodySpec req = restClient.post().uri(endpoint);
        if (cfg.apiKey() != null && !cfg.apiKey().isBlank()) {
            req = req.header(HttpHeaders.AUTHORIZATION, "Bearer " + cfg.apiKey());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.modelName());
        body.put("temperature", 0.0);
        body.put("max_tokens", RagConstants.PDF_VISION_MAX_TOKENS);
        body.put("messages", List.of(
                Map.of("role", "system", "content", SYSTEM_PROMPT),
                Map.of("role", "user", "content", List.of(
                        Map.of("type", "text", "text", userPrompt),
                        Map.of("type", "image_url", "image_url", Map.of("url", "data:image/png;base64," + base64Png))
                ))
        ));
        Map<String, Object> resp = req.body(body).retrieve().body(Map.class);
        if (resp != null && resp.get("choices") instanceof List<?> choices && !choices.isEmpty()) {
            Object first = choices.getFirst();
            if (first instanceof Map<?, ?> choice && choice.get("message") instanceof Map<?, ?> message) {
                Object content = message.get("content");
                return content != null ? String.valueOf(content) : null;
            }
        }
        return null;
    }

    /** 调用本地 Ollama 多模态 {@code /api/chat} 接口。 */
    @SuppressWarnings("unchecked")
    private String invokeOllamaVision(String baseUrl, String modelName, String userPrompt, String base64Png) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modelName);
        body.put("stream", false);
        body.put("options", Map.of("temperature", 0.0));
        body.put("messages", List.of(
                Map.of("role", "system", "content", SYSTEM_PROMPT),
                Map.of("role", "user", "content", userPrompt, "images", List.of(base64Png))
        ));
        Map<String, Object> resp = restClient.post()
                .uri(baseUrl + "/api/chat")
                .body(body)
                .retrieve()
                .body(Map.class);
        if (resp != null && resp.get("message") instanceof Map<?, ?> message) {
            Object content = message.get("content");
            return content != null ? String.valueOf(content) : null;
        }
        return null;
    }

    /** 剥离模型偶发输出的最外层 markdown 代码围栏。 */
    private String stripOuterMarkdownFence(String raw) {
        if (raw.startsWith("```markdown") || raw.startsWith("```md") || raw.startsWith("```")) {
            int firstNewline = raw.indexOf('\n');
            int lastFence = raw.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return raw.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return raw;
    }
}
