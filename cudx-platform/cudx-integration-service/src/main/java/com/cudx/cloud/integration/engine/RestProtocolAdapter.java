package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeoutException;

/**
 * 标准 HTTP REST 协议适配器（支持安全出站防 SSRF、禁重定向、JSON 防注入模板插值、响应体上限与字段路径提取）。
 */
@Slf4j
@Component
public class RestProtocolAdapter implements ProtocolAdapter {

    private final ObjectMapper objectMapper;
    private final IntegrationSecurityProperties securityProperties;
    private final SafeOutboundHttpClient httpClient;

    /**
     * 构造 REST 协议适配器。
     *
     * @param objectMapper       JSON 序列化器
     * @param securityProperties 集成安全出站配置
     */
    public RestProtocolAdapter(ObjectMapper objectMapper, IntegrationSecurityProperties securityProperties) {
        this.objectMapper = objectMapper;
        this.securityProperties = securityProperties;
        this.httpClient = new SafeOutboundHttpClient();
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

        String requestUrl = buildSafeUrl(ctx, params);
        Map<String, String> headers = buildSafeHeaders(endpoint, ctx.auth().headers(), ctx.extraHeaders(), params);
        String contentType = headers.getOrDefault("Content-Type", MediaType.APPLICATION_JSON_VALUE);
        boolean isJsonBody = contentType.toLowerCase(Locale.ROOT).contains("json");
        String renderedBody = isJsonBody
                ? TemplateRenderUtil.renderJson(endpoint.getBodyTemplate(), params)
                : TemplateRenderUtil.render(endpoint.getBodyTemplate(), params);

        if (!renderedBody.isBlank() && ("POST".equals(methodStr) || "PUT".equals(methodStr) || "PATCH".equals(methodStr))) {
            headers.putIfAbsent("Content-Type", contentType);
        }

        int timeoutMs = resolveTimeoutMs(system, endpoint);
        SafeOutboundHttpClient.OutboundRequest outboundReq = new SafeOutboundHttpClient.OutboundRequest(
                requestUrl,
                methodStr,
                headers,
                renderedBody,
                timeoutMs,
                securityProperties.isStrictExternalOnly(),
                securityProperties.getMaxResponseBytes()
        );

        try {
            SafeOutboundHttpClient.OutboundResponse response = httpClient.execute(outboundReq);
            int statusCode = response.statusCode();
            String responseBody = response.body() != null ? response.body() : "";
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);

            if (statusCode >= 300 && statusCode < 400) {
                return new ProtocolExecutionResult(
                        false, statusCode, requestUrl, methodStr, headers, renderedBody,
                        responseBody, Map.of(), "外部接口返回重定向（HTTP " + statusCode + "），出于安全策略已禁止自动跳转", durationMs
                );
            }

            Map<String, Object> jsonRoot = tryParseJsonObject(responseBody);
            boolean bizOk = evaluateSuccessRule(statusCode, jsonRoot, endpoint.getSuccessRule());
            Map<String, Object> extracted = extractFields(jsonRoot, endpoint.getExtractRules());
            String errorMsg = bizOk
                    ? ""
                    : (statusCode < 200 || statusCode >= 300
                    ? "外部接口返回异常状态（HTTP " + statusCode + "）"
                    : "业务成功判定未通过（HTTP " + statusCode + "）");

            return new ProtocolExecutionResult(
                    bizOk, statusCode, requestUrl, methodStr, headers, renderedBody,
                    responseBody, extracted, errorMsg, durationMs
            );
        } catch (BusinessException ex) {
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
            return new ProtocolExecutionResult(
                    false, 0, requestUrl, methodStr, headers, renderedBody,
                    "", Map.of(), ex.getMessage(), durationMs
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
            return new ProtocolExecutionResult(
                    false, 0, requestUrl, methodStr, headers, renderedBody,
                    "", Map.of(), "外部 REST 接口调用已取消", durationMs
            );
        } catch (Exception ex) {
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
            String errorMsg = classifyTransportErrorMessage(ex);
            log.warn("REST 外部接口调用失败: endpointCode={}, classified={}, reason={}",
                    endpoint.getEndpointCode(), errorMsg, ex.getMessage());
            return new ProtocolExecutionResult(
                    false, 0, requestUrl, methodStr, headers, renderedBody,
                    "", Map.of(), errorMsg, durationMs
            );
        }
    }

    /**
     * 按异常原因链区分“建连失败（请求未送达，可安全重试）”与“响应超时/通信中断（结果不确定，需人工核实）”。
     *
     * @param ex 传输层异常
     * @return 面向调用方的结构化错误说明
     */
    private String classifyTransportErrorMessage(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof ConnectException
                    || cur instanceof UnknownHostException
                    || cur instanceof NoRouteToHostException) {
                return "外部 REST 接口连接被拒绝或目标地址不可达";
            }
            if (cur instanceof HttpTimeoutException
                    || cur instanceof SocketTimeoutException
                    || cur instanceof TimeoutException) {
                return "外部 REST 接口响应超时";
            }
            cur = cur.getCause();
        }
        return "外部 REST 接口通信异常（结果待核实）";
    }

    /**
     * 安全拼接目标 URL：严禁接口路径插值覆盖基础主机地址或发起路径穿越。
     */
    String buildSafeUrl(ProtocolExecutionContext ctx, Map<String, Object> params) {
        String cleanBase = ctx.system().getBaseUrl() != null ? ctx.system().getBaseUrl().trim() : "";
        String renderedPath = TemplateRenderUtil.render(ctx.endpoint().getPath(), params).trim();
        assertSafeRelativePath(renderedPath);

        String fullUrl;
        if (cleanBase.endsWith("/") && renderedPath.startsWith("/")) {
            fullUrl = cleanBase.substring(0, cleanBase.length() - 1) + renderedPath;
        } else if (!cleanBase.endsWith("/") && !renderedPath.isEmpty() && !renderedPath.startsWith("/")) {
            fullUrl = cleanBase + "/" + renderedPath;
        } else {
            fullUrl = cleanBase + renderedPath;
        }

        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(fullUrl);
        Map<String, String> queryMap = parseStringMap(ctx.endpoint().getQueryTemplate());
        for (Map.Entry<String, String> entry : queryMap.entrySet()) {
            builder.queryParam(entry.getKey(), TemplateRenderUtil.render(entry.getValue(), params));
        }
        Map<String, String> authQuery = ctx.auth().queryParams();
        if (authQuery != null) {
            authQuery.forEach(builder::queryParam);
        }
        String finalUrl = builder.build(false).toUriString();
        assertSameAuthority(cleanBase, finalUrl);
        return finalUrl;
    }

    /**
     * 安全合并请求头：禁止外部额外请求头覆盖系统认证头或注入内部身份头。
     */
    Map<String, String> buildSafeHeaders(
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
            if (!isForbiddenOverrideHeader(entry.getKey())) {
                headers.put(entry.getKey(), TemplateRenderUtil.render(entry.getValue(), params));
            }
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                if (!isForbiddenOverrideHeader(entry.getKey())) {
                    headers.put(entry.getKey(), entry.getValue());
                }
            }
        }
        // 系统认证头最后写入，保证绝不被模板或调试 extraHeaders 覆盖
        if (authHeaders != null) {
            headers.putAll(authHeaders);
        }
        return headers;
    }

    static void assertSafeRelativePath(String renderedPath) {
        if (renderedPath == null || renderedPath.isEmpty()) {
            return;
        }
        String lower = renderedPath.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("//") || lower.contains("://")
                || renderedPath.contains("@") || renderedPath.contains("..")) {
            // 接口路径不允许覆盖目标主机地址或包含非法路径字符
            throw BusinessException.of(IntegrationErrorCode.REST_PATH_INVALID);
        }
    }

    static void assertSameAuthority(String baseUrl, String finalUrl) {
        URI baseUri = URI.create(baseUrl);
        URI targetUri = URI.create(finalUrl);
        if (!Objects.equals(baseUri.getScheme(), targetUri.getScheme())
                || !Objects.equals(baseUri.getHost(), targetUri.getHost())
                || baseUri.getPort() != targetUri.getPort()) {
            // 最终请求目标与外部系统基础地址不一致，已拒绝执行
            throw BusinessException.of(IntegrationErrorCode.REST_TARGET_HOST_MISMATCH);
        }
    }

    static boolean isForbiddenOverrideHeader(String headerName) {
        if (headerName == null || headerName.isBlank()) {
            return true;
        }
        String lower = headerName.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("x-user-")
                || lower.equals("x-tenant-id")
                || lower.startsWith("x-org-")
                || lower.equals("x-data-scope")
                || lower.equals("x-allowed-org-ids")
                || lower.startsWith("x-internal-");
    }

    /**
     * 尝试将响应体文本反序列化为 JSON 对象 Map，非 JSON 对象或解析失败时返回空 Map。
     *
     * @param raw 原始响应文本
     * @return 解析后的 JSON 对象 Map
     */
    private Map<String, Object> tryParseJsonObject(String raw) {
        if (raw == null || !raw.trim().startsWith("{")) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.debug("REST 响应体非标准 JSON 对象: reason={}", ex.getMessage());
            return Map.of();
        }
    }

    /**
     * 根据 HTTP 状态码与接口配置的业务成功判定规则判断调用是否成功。
     *
     * @param statusCode      HTTP 响应状态码
     * @param jsonRoot        解析后的响应 JSON 根对象
     * @param successRuleJson 业务成功判定规则 JSON（含 {@code path} 与 {@code equals}）
     * @return 调用是否成功
     */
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

    /**
     * 按点分路径映射规则从 JSON 响应中提取目标业务字段，未配置规则时返回完整响应对象。
     *
     * @param jsonRoot         解析后的响应 JSON 根对象
     * @param extractRulesJson 字段提取规则 JSON（输出字段名 -> 源路径）
     * @return 提取后的字段 Map
     */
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

    /**
     * 将 JSON 对象文本反序列化为字符串键值 Map。
     *
     * @param json 模板或映射规则 JSON
     * @return 字符串键值 Map
     */
    private Map<String, String> parseStringMap(String json) {
        if (json == null || json.isBlank() || "{}".equals(json.trim())) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (Exception ex) {
            log.warn("解析 REST 模板映射 JSON 失败: reason={}", ex.getMessage());
            return Map.of();
        }
    }

    /**
     * 将 JSON 对象文本反序列化为通用对象键值 Map。
     *
     * @param json 规则配置 JSON
     * @return 对象键值 Map
     */
    private Map<String, Object> parseObjectMap(String json) {
        if (json == null || json.isBlank() || "{}".equals(json.trim())) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("解析 REST 规则 JSON 失败: reason={}", ex.getMessage());
            return Map.of();
        }
    }

    /**
     * 计算接口生效超时时间（优先级：接口级 > 系统级 > 默认 15 秒），并受安全上限钳制。
     *
     * @param system   外部系统配置实体
     * @param endpoint 外部接口配置实体
     * @return 生效超时毫秒数
     */
    private int resolveTimeoutMs(IntSystemEntity system, IntEndpointEntity endpoint) {
        int raw = (endpoint.getTimeoutMs() != null && endpoint.getTimeoutMs() > 0)
                ? endpoint.getTimeoutMs()
                : ((system.getTimeoutMs() != null && system.getTimeoutMs() > 0) ? system.getTimeoutMs() : 15_000);
        return Math.min(SafeOutboundHttpClient.clampTimeout(raw), securityProperties.getMaxTimeoutMs());
    }
}
