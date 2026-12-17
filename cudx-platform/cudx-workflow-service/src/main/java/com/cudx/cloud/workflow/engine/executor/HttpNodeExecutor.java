package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * HTTP 外部/内部 Webhook 调用节点执行器。
 * <p>
 * 支持 GET / POST / PUT / DELETE、Header 与 Body 模板变量插值，响应为 JSON 时自动解析并写入上下文。
 */
@Slf4j
@Component
public class HttpNodeExecutor implements NodeExecutor {

    private final TemplateExpressionResolver expressionResolver;
    private final ObjectMapper objectMapper;

    public HttpNodeExecutor(TemplateExpressionResolver expressionResolver, ObjectMapper objectMapper) {
        this.expressionResolver = expressionResolver;
        this.objectMapper = objectMapper;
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

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(Math.min(timeoutSec, 10)));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSec));
        RestClient client = RestClient.builder().requestFactory(factory).build();

        RestClient.RequestBodySpec spec = client.method(method).uri(resolvedUrl);
        applyHeaders(spec, config.get("headers"), context.variables());

        String bodyTemplate = asString(config.get("bodyTemplate"));
        if (!bodyTemplate.isBlank() && (method == HttpMethod.POST || method == HttpMethod.PUT || method == HttpMethod.PATCH)) {
            String renderedBody = expressionResolver.render(bodyTemplate, context.variables());
            spec.contentType(MediaType.APPLICATION_JSON).body(renderedBody);
        }

        ResponseEntity<String> response = spec.retrieve().toEntity(String.class);
        int statusCode = response.getStatusCode().value();
        String responseBody = response.getBody() != null ? response.getBody() : "";

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("statusCode", statusCode);
        output.put("url", resolvedUrl);
        output.put("method", method.name());
        output.put("body", responseBody);

        try {
            if (responseBody.trim().startsWith("{")) {
                Map<String, Object> jsonMap = objectMapper.readValue(
                        responseBody, new TypeReference<LinkedHashMap<String, Object>>() {});
                output.put("data", jsonMap);
            }
        } catch (Exception ex) {
            log.debug("HTTP node response body is not a JSON object: {}", ex.getMessage());
        }

        return NodeExecutionResult.continueWith(output);
    }

    private void applyHeaders(RestClient.RequestBodySpec spec, Object rawHeaders, Map<String, Object> vars) {
        if (rawHeaders instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    String key = String.valueOf(entry.getKey()).trim();
                    String val = expressionResolver.render(String.valueOf(entry.getValue()), vars);
                    if (!key.isBlank()) {
                        spec.header(key, val);
                    }
                }
            }
        } else if (rawHeaders instanceof String json && !json.isBlank()) {
            try {
                Map<String, String> parsed = objectMapper.readValue(
                        json, new TypeReference<LinkedHashMap<String, String>>() {});
                for (Map.Entry<String, String> entry : parsed.entrySet()) {
                    if (entry.getKey() != null && !entry.getKey().isBlank()) {
                        spec.header(entry.getKey().trim(), expressionResolver.render(entry.getValue(), vars));
                    }
                }
            } catch (Exception ex) {
                log.warn("Failed to parse HTTP node headers JSON: {}", ex.getMessage());
            }
        }
    }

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

    private String asString(Object raw) {
        return raw != null ? String.valueOf(raw) : "";
    }
}
