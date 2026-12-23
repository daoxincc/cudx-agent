package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 统一安全出站 HTTP 客户端（基于 JDK 21 {@link HttpClient}）。
 * <p>
 * 内置以下安全与稳定性防线：
 * <ul>
 *     <li>每次出站前强制执行 {@link UrlSafetyValidator} SSRF 校验（支持严格公网模式与受控内网端点模式）；</li>
 *     <li>强制关闭 HTTP 3xx 自动重定向（{@link HttpClient.Redirect#NEVER}），杜绝 302 跳转穿透内网；</li>
 *     <li>流式读取响应体并严格限制最大字节数，防止超大响应体触发 OOM；</li>
 *     <li>内置连接池复用与超时上下限夹紧，并原生响应线程中断（支持任务取消）。</li>
 * </ul>
 */
public class SafeOutboundHttpClient {

    /** 默认单次请求超时（15 秒）。 */
    public static final int DEFAULT_TIMEOUT_MS = 15_000;

    /** 允许配置的最大单次请求超时（60 秒）。 */
    public static final int MAX_TIMEOUT_MS = 60_000;

    /** 允许配置的最小单次请求超时（1 秒）。 */
    public static final int MIN_TIMEOUT_MS = 1_000;

    /** 默认响应体最大字节数（5 MB）。 */
    public static final int DEFAULT_MAX_RESPONSE_BYTES = 5 * 1024 * 1024;

    /** 允许配置的最大响应体字节数上限（10 MB）。 */
    public static final int HARD_MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    private static final int READ_BUFFER_SIZE = 8192;
    private static final Set<String> RESTRICTED_REQUEST_HEADERS = Set.of(
            "host", "content-length", "connection", "upgrade", "expect", "transfer-encoding"
    );

    private final HttpClient httpClient;

    /**
     * 使用默认共享配置构造安全出站 HTTP 客户端（禁用自动重定向，建连超时 10 秒）。
     */
    public SafeOutboundHttpClient() {
        this(HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build());
    }

    /**
     * 使用自定义 {@link HttpClient} 实例构造安全出站客户端（便于单元测试或自定义 TLS 配置）。
     *
     * @param httpClient JDK HttpClient 实例
     */
    public SafeOutboundHttpClient(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    /**
     * 出站 HTTP 请求参数对象。
     *
     * @param url              目标 URL
     * @param method           HTTP 方法（GET / POST / PUT / PATCH / DELETE / HEAD）
     * @param headers          请求头映射
     * @param body             请求体文本（可为 {@code null}）
     * @param timeoutMs        超时毫秒数（自动夹紧在 1s~60s）
     * @param strictExternal   是否启用严格公网 SSRF 校验（{@code true} 拦截所有私有/回环网段）
     * @param maxResponseBytes 允许读取的最大响应体字节数
     */
    public record OutboundRequest(
            String url,
            String method,
            Map<String, String> headers,
            String body,
            int timeoutMs,
            boolean strictExternal,
            int maxResponseBytes
    ) {
        /**
         * 使用默认超时与默认 5MB 响应上限构造请求。
         */
        public static OutboundRequest of(String url, String method, Map<String, String> headers, String body) {
            return new OutboundRequest(
                    url, method, headers, body, DEFAULT_TIMEOUT_MS, false, DEFAULT_MAX_RESPONSE_BYTES);
        }
    }

    /**
     * 出站 HTTP 响应结果对象。
     *
     * @param statusCode HTTP 状态码
     * @param body       响应体文本（UTF-8）
     * @param truncated  响应体是否因超出字节上限被安全截断
     */
    public record OutboundResponse(int statusCode, String body, boolean truncated) {}

    /**
     * 校验目标 URL 安全性并执行受控出站 HTTP 请求。
     *
     * @param request 出站请求参数
     * @return 受字节上限保护的响应结果
     * @throws IOException          网络连接或读写异常
     * @throws InterruptedException 当前线程被主动中断（如任务取消）
     */
    public OutboundResponse execute(OutboundRequest request) throws IOException, InterruptedException {
        if (request == null) {
            throw BusinessException.badRequest("出站请求参数不能为空");
        }
        URI safeUri = request.strictExternal()
                ? UrlSafetyValidator.validateExternalUrl(request.url())
                : UrlSafetyValidator.validateControlledEndpointUrl(request.url());

        String normalizedMethod = (request.method() == null || request.method().isBlank())
                ? "GET"
                : request.method().trim().toUpperCase(Locale.ROOT);
        int effectiveTimeoutMs = clampTimeout(request.timeoutMs());
        int effectiveMaxBytes = clampMaxBytes(request.maxResponseBytes());

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(safeUri)
                .timeout(Duration.ofMillis(effectiveTimeoutMs));

        if (request.headers() != null) {
            for (Map.Entry<String, String> entry : request.headers().entrySet()) {
                String key = entry.getKey();
                String val = entry.getValue();
                if (key == null || key.isBlank() || val == null) {
                    continue;
                }
                if (RESTRICTED_REQUEST_HEADERS.contains(key.trim().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                builder.setHeader(key.trim(), val);
            }
        }

        HttpRequest.BodyPublisher publisher = (request.body() != null && !request.body().isEmpty()
                && !("GET".equals(normalizedMethod) || "HEAD".equals(normalizedMethod)))
                ? HttpRequest.BodyPublishers.ofString(request.body(), StandardCharsets.UTF_8)
                : HttpRequest.BodyPublishers.noBody();
        builder.method(normalizedMethod, publisher);

        HttpResponse<InputStream> response = httpClient.send(
                builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        return readBoundedBody(response.statusCode(), response.body(), effectiveMaxBytes);
    }

    /**
     * 以流式分块读取响应体，超过上限立即截断并关闭底层流，防止 OOM。
     *
     * @param statusCode HTTP 状态码
     * @param stream     响应输入流
     * @param maxBytes   最大允许读取字节数
     * @return 响应结果
     * @throws IOException 读取异常
     */
    static OutboundResponse readBoundedBody(int statusCode, InputStream stream, int maxBytes) throws IOException {
        if (stream == null) {
            return new OutboundResponse(statusCode, "", false);
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, READ_BUFFER_SIZE));
            byte[] buf = new byte[READ_BUFFER_SIZE];
            int total = 0;
            boolean truncated = false;
            int read;
            while ((read = in.read(buf)) != -1) {
                if (total + read > maxBytes) {
                    int remaining = maxBytes - total;
                    if (remaining > 0) {
                        out.write(buf, 0, remaining);
                    }
                    truncated = true;
                    break;
                }
                out.write(buf, 0, read);
                total += read;
            }
            return new OutboundResponse(statusCode, out.toString(StandardCharsets.UTF_8), truncated);
        }
    }

    /**
     * 将超时毫秒数夹紧到合法安全区间 {@code [1000, 60000]}。
     *
     * @param timeoutMs 原始超时毫秒数
     * @return 生效超时毫秒数
     */
    public static int clampTimeout(int timeoutMs) {
        if (timeoutMs <= 0) {
            return DEFAULT_TIMEOUT_MS;
        }
        return Math.max(MIN_TIMEOUT_MS, Math.min(timeoutMs, MAX_TIMEOUT_MS));
    }

    /**
     * 将响应体最大字节数夹紧到合法安全区间 {@code [1024, 10MB]}。
     *
     * @param maxBytes 原始最大字节数
     * @return 生效最大字节数
     */
    public static int clampMaxBytes(int maxBytes) {
        if (maxBytes <= 0) {
            return DEFAULT_MAX_RESPONSE_BYTES;
        }
        return Math.max(1024, Math.min(maxBytes, HARD_MAX_RESPONSE_BYTES));
    }
}
