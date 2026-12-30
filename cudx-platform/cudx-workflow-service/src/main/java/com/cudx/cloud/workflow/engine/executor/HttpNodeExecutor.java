package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * HTTP 外部/内部 Webhook 调用节点执行器。
 * <p>
 * 支持 GET / POST / PUT / DELETE、Header 与 Body 模板变量插值，响应为 JSON 时自动解析并写入上下文；
 * 底层统一通过 {@link SafeOutboundHttpClient} 执行受控出站调用（内置 DNS 校验与 IP 连接绑定、禁 3xx 重定向与响应体上限截断）。
 */
@Slf4j
@Component
public class HttpNodeExecutor implements NodeExecutor {

    private final TemplateExpressionResolver expressionResolver;
    private final ObjectMapper objectMapper;
    private final SafeOutboundHttpClient safeOutboundHttpClient;

    /**
     * 构造 HTTP 节点执行器。
     *
     * @param expressionResolver 模板表达式解析器
     * @param objectMapper       JSON 序列化器
     */
    public HttpNodeExecutor(TemplateExpressionResolver expressionResolver, ObjectMapper objectMapper) {
        this.expressionResolver = expressionResolver;
        this.objectMapper = objectMapper;
        this.safeOutboundHttpClient = new SafeOutboundHttpClient();
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.HTTP;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        String rawUrl = asString(config.get("url"));
        String resolvedUrl = expressionResolver.render(rawUrl, context.variables()).trim();
        if (resolvedUrl.isBlank() || (!resolvedUrl.startsWith("http://") && !resolvedUrl.startsWith("https://"))) {
            throw new IllegalArgumentException("HTTP 节点 URL 必须以 http:// 或 https:// 开头");
        }

        String methodStr = asString(config.get("method"));
        HttpMethod method = HttpMethod.valueOf(methodStr.isBlank() ? "POST" : methodStr.trim().toUpperCase(Locale.ROOT));
        int timeoutSec = parseTimeout(config.get("timeoutSeconds"), 15);
        int timeoutMs = SafeOutboundHttpClient.clampTimeout(timeoutSec * 1000);

        Map<String, String> headers = resolveHeaders(config.get("headers"), context.variables());
        String renderedBody = null;
        String bodyTemplate = asString(config.get("bodyTemplate"));
        if (!bodyTemplate.isBlank() && (method == HttpMethod.POST || method == HttpMethod.PUT || method == HttpMethod.PATCH)) {
            renderedBody = expressionResolver.render(bodyTemplate, context.variables());
            headers.putIfAbsent(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        }

        SafeOutboundHttpClient.OutboundRequest outboundReq = new SafeOutboundHttpClient.OutboundRequest(
                resolvedUrl,
                method.name(),
                headers,
                renderedBody,
                timeoutMs,
                false,
                SafeOutboundHttpClient.DEFAULT_MAX_RESPONSE_BYTES
        );
        SafeOutboundHttpClient.OutboundResponse response;
        try {
            response = safeOutboundHttpClient.execute(outboundReq);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP 节点调用被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("HTTP 节点调用失败: " + ex.getMessage(), ex);
        }

        int statusCode = response.statusCode();
        String responseBody = response.body() != null ? response.body() : "";

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("statusCode", statusCode);
        output.put("url", resolvedUrl);
        output.put("method", method.name());
        output.put("body", responseBody);

        Map<String, Object> parsedJson = null;
        try {
            if (responseBody.trim().startsWith("{")) {
                parsedJson = objectMapper.readValue(
                        responseBody, new TypeReference<LinkedHashMap<String, Object>>() {});
                output.put("data", parsedJson);
            }
        } catch (Exception ex) {
            log.debug("HTTP 节点响应体非 JSON 对象格式，跳过结构化解析: {}", ex.getMessage());
        }

        // 严格 HTTP 状态码判定（默认开启，防止 4xx/5xx 伪装成流程成功）
        boolean failOnHttpError = !Boolean.FALSE.equals(config.get("failOnHttpError"));
        if (failOnHttpError && (statusCode < 200 || statusCode >= 300)) {
            return NodeExecutionResult.failed("HTTP 节点返回非成功状态码: " + statusCode);
        }

        // 可选业务成功字段校验（防止 HTTP 200 携带业务失败码伪装成功）
        String bizField = asString(config.get("businessSuccessField")).trim();
        if (!bizField.isBlank()) {
            String expectedVal = asString(config.get("businessSuccessValue")).trim();
            Object actualVal = parsedJson != null ? parsedJson.get(bizField) : null;
            if (actualVal == null || (!expectedVal.isBlank() && !expectedVal.equals(String.valueOf(actualVal)))) {
                return NodeExecutionResult.failed("HTTP 节点业务结果校验未通过: " + bizField + "=" + actualVal);
            }
        }

        return NodeExecutionResult.continueWith(output);
    }

    /**
     * 解析并渲染 HTTP 请求头映射。
     *
     * @param rawHeaders 原始请求头配置（Map 或 JSON 字符串）
     * @param vars       流程上下文变量
     * @return 渲染后的请求头键值对
     */
    private Map<String, String> resolveHeaders(Object rawHeaders, Map<String, Object> vars) {
        Map<String, String> result = new LinkedHashMap<>();
        if (rawHeaders instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    String key = String.valueOf(entry.getKey()).trim();
                    String val = expressionResolver.render(String.valueOf(entry.getValue()), vars);
                    if (!key.isBlank()) {
                        result.put(key, val);
                    }
                }
            }
        } else if (rawHeaders instanceof String json && !json.isBlank()) {
            try {
                Map<String, String> parsed = objectMapper.readValue(
                        json, new TypeReference<LinkedHashMap<String, String>>() {});
                for (Map.Entry<String, String> entry : parsed.entrySet()) {
                    if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                        result.put(entry.getKey().trim(), expressionResolver.render(entry.getValue(), vars));
                    }
                }
            } catch (Exception ex) {
                log.warn("解析 HTTP 节点请求头 JSON 配置失败: {}", ex.getMessage());
            }
        }
        return result;
    }

    /**
     * 解析 HTTP 超时秒数配置并限制在 [1, 120] 秒范围内。
     *
     * @param raw        原始超时配置
     * @param defaultVal 缺省超时秒数
     * @return 有效超时秒数
     */
    private int parseTimeout(Object raw, int defaultVal) {
        if (raw == null) {
            return defaultVal;
        }
        try {
            int val = Integer.parseInt(String.valueOf(raw).trim());
            return Math.max(1, Math.min(val, 120));
        } catch (NumberFormatException ex) {
            return defaultVal;
        }
    }

    /**
     * 将对象安全转换为字符串，null 时返回空串。
     *
     * @param raw 原始对象
     * @return 非空字符串
     */
    private String asString(Object raw) {
        return raw != null ? String.valueOf(raw) : "";
    }
}
