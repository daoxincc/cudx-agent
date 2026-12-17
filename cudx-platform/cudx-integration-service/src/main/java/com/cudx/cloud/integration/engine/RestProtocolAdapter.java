package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 标准 HTTP REST 协议适配器（支持 JSON/Form 模板插值、业务成功判定与字段路径提取）。
 */
@Slf4j
@Component
public class RestProtocolAdapter implements ProtocolAdapter {

    private final ObjectMapper objectMapper;

    public RestProtocolAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(IntegrationProtocol protocol) {
        return protocol == IntegrationProtocol.REST;
    }

    @Override
    public ProtocolExecutionResult execute(ProtocolExecutionContext ctx) {
        long startMs = System.currentTimeMillis();
        IntSystemEntity system = ctx.system();
        IntEndpointEntity endpoint = ctx.endpoint();
        Map<String, Object> params = ctx.params() != null ? ctx.params() : Map.of();

        String methodStr = endpoint.getHttpMethod() != null && !endpoint.getHttpMethod().isBlank()
                ? endpoint.getHttpMethod().trim().toUpperCase(Locale.ROOT)
                : "POST";
        HttpMethod method = HttpMethod.valueOf(methodStr);

        String requestUrl = buildUrl(ctx, params);
        Map<String, String> headers = buildHeaders(endpoint, ctx.auth().headers(), ctx.extraHeaders(), params);
        String renderedBody = TemplateRenderUtil.render(endpoint.getBodyTemplate(), params);

        int timeoutMs = resolveTimeoutMs(system, endpoint);
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(Math.min(timeoutMs, 10000)));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        RestClient client = RestClient.builder().requestFactory(factory).build();

        try {
            RestClient.RequestBodySpec spec = client.method(method).uri(requestUrl);
            headers.forEach(spec::header);
            if (!renderedBody.isBlank() && (method == HttpMethod.POST || method == HttpMethod.PUT || method == HttpMethod.PATCH)) {
                String contentType = headers.getOrDefault("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                spec.contentType(MediaType.parseMediaType(contentType)).body(renderedBody);
            }

            ResponseEntity<String> response = spec.retrieve().toEntity(String.class);
            int statusCode = response.getStatusCode().value();
            String responseBody = response.getBody() != null ? response.getBody() : "";
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);

            Map<String, Object> jsonRoot = tryParseJsonObject(responseBody);
            boolean bizOk = evaluateSuccessRule(statusCode, jsonRoot, endpoint.getSuccessRule());
            Map<String, Object> extracted = extractFields(jsonRoot, endpoint.getExtractRules());
            String errorMsg = bizOk ? "" : "业务成功判定未通过（HTTP " + statusCode + "）";

            return new ProtocolExecutionResult(
                    bizOk, statusCode, requestUrl, methodStr, headers, renderedBody,
                    responseBody, extracted, errorMsg, durationMs
            );
        } catch (RestClientResponseException ex) {
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
            return new ProtocolExecutionResult(
                    false, ex.getStatusCode().value(), requestUrl, methodStr, headers, renderedBody,
                    ex.getResponseBodyAsString(), Map.of(),
                    "HTTP " + ex.getStatusCode().value() + ": " + ex.getStatusText(), durationMs
            );
        } catch (Exception ex) {
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
            log.warn("REST call failed for endpoint {}: {}", endpoint.getEndpointCode(), ex.getMessage());
            return new ProtocolExecutionResult(
                    false, 0, requestUrl, methodStr, headers, renderedBody,
                    "", Map.of(), ex.getMessage() != null ? ex.getMessage() : "外部 REST 接口调用异常", durationMs
            );
        }
    }

    private String buildUrl(ProtocolExecutionContext ctx, Map<String, Object> params) {
        String baseUrl = ctx.system().getBaseUrl();
        String pathTemplate = ctx.endpoint().getPath();
        String queryTemplateJson = ctx.endpoint().getQueryTemplate();
        Map<String, String> authQuery = ctx.auth().queryParams();
        String cleanBase = baseUrl != null ? baseUrl.trim() : "";
        String renderedPath = TemplateRenderUtil.render(pathTemplate, params).trim();
        String fullUrl;
        if (renderedPath.startsWith("http://") || renderedPath.startsWith("https://")) {
            fullUrl = renderedPath;
        } else {
            if (cleanBase.endsWith("/") && renderedPath.startsWith("/")) {
                fullUrl = cleanBase.substring(0, cleanBase.length() - 1) + renderedPath;
            } else if (!cleanBase.endsWith("/") && !renderedPath.isEmpty() && !renderedPath.startsWith("/")) {
                fullUrl = cleanBase + "/" + renderedPath;
            } else {
                fullUrl = cleanBase + renderedPath;
            }
        }

        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(fullUrl);
        Map<String, String> queryMap = parseStringMap(queryTemplateJson);
        for (Map.Entry<String, String> entry : queryMap.entrySet()) {
            builder.queryParam(entry.getKey(), TemplateRenderUtil.render(entry.getValue(), params));
        }
        if (authQuery != null) {
            authQuery.forEach(builder::queryParam);
        }
        return builder.build(false).toUriString();
    }

    private Map<String, String> buildHeaders(
            IntEndpointEntity endpoint,
            Map<String, String> authHeaders,
            Map<String, String> extraHeaders,
            Map<String, Object> params
    ) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (endpoint.getContentType() != null && !endpoint.getContentType().isBlank()) {
            headers.put("Content-Type", endpoint.getContentType().trim());
        }
        Map<String, String> tplHeaders = parseStringMap(endpoint.getHeadersTemplate());
        for (Map.Entry<String, String> entry : tplHeaders.entrySet()) {
            headers.put(entry.getKey(), TemplateRenderUtil.render(entry.getValue(), params));
        }
        if (authHeaders != null) {
            headers.putAll(authHeaders);
        }
        if (extraHeaders != null) {
            headers.putAll(extraHeaders);
        }
        return headers;
    }

    private Map<String, Object> tryParseJsonObject(String raw) {
        if (raw == null || !raw.trim().startsWith("{")) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.debug("REST response is not a JSON object: {}", ex.getMessage());
            return Map.of();
        }
    }

    private boolean evaluateSuccessRule(int statusCode, Map<String, Object> jsonRoot, String successRuleJson) {
        if (statusCode < 200 || statusCode >= 300) {
            return false;
        }
        Map<String, Object> rule = parseObjectMap(successRuleJson);
        if (rule.isEmpty()) {
            return true;
        }
        Object pathObj = rule.get("path");
        if (pathObj == null || String.valueOf(pathObj).isBlank()) {
            return true;
        }
        Object actual = TemplateRenderUtil.resolvePath(jsonRoot, String.valueOf(pathObj).trim());
        Object expected = rule.get("equals");
        return Objects.equals(String.valueOf(actual), String.valueOf(expected));
    }

    private Map<String, Object> extractFields(Map<String, Object> jsonRoot, String extractRulesJson) {
        Map<String, String> rules = parseStringMap(extractRulesJson);
        if (rules.isEmpty()) {
            return jsonRoot;
        }
        Map<String, Object> extracted = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : rules.entrySet()) {
            Object val = TemplateRenderUtil.resolvePath(jsonRoot, entry.getValue());
            extracted.put(entry.getKey(), val);
        }
        return extracted;
    }

    private Map<String, String> parseStringMap(String json) {
        if (json == null || json.isBlank() || "{}".equals(json.trim())) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (Exception ex) {
            log.warn("Failed to parse REST template map JSON: {}", ex.getMessage());
            return Map.of();
        }
    }

    private Map<String, Object> parseObjectMap(String json) {
        if (json == null || json.isBlank() || "{}".equals(json.trim())) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("Failed to parse REST rule JSON: {}", ex.getMessage());
            return Map.of();
        }
    }

    private int resolveTimeoutMs(IntSystemEntity system, IntEndpointEntity endpoint) {
        if (endpoint.getTimeoutMs() != null && endpoint.getTimeoutMs() > 0) {
            return endpoint.getTimeoutMs();
        }
        return (system.getTimeoutMs() != null && system.getTimeoutMs() > 0) ? system.getTimeoutMs() : 15000;
    }
}
