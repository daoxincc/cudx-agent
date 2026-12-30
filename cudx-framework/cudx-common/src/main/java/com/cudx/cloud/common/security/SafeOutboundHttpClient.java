package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 统一安全出站 HTTP 客户端（基于 Apache HttpClient 5 + 自定义 {@link DnsResolver} 连接级 IP 绑定）。
 * <p>
 * 内置以下安全与稳定性防线：
 * <ul>
 *     <li><b>DNS 校验与连接绑定（根除 DNS Rebinding / TOCTOU）</b>：每次出站前由 {@link UrlSafetyValidator}
 *         一次性解析并校验目标主机的全部 IP，将校验通过的 {@link InetAddress} 绑定到当前请求的底层 TCP 连接建立过程，
 *         同时完整保留 HTTP {@code Host} 请求头与 HTTPS TLS SNI / X.509 证书主机名校验；</li>
 *     <li><b>双模式物理隔离连接池</b>：严格公网模式与受控内网端点模式使用各自独立的连接管理器与 {@link DnsResolver}，
 *         绝不跨模式复用连接，且不走 JVM 默认代理以免绕过直连 IP 校验；</li>
 *     <li><b>强制禁用 HTTP 3xx 自动重定向与自动重试</b>：杜绝 302 跳转穿透内网或元数据服务；</li>
 *     <li><b>流式响应体字节上限截断</b>：超过上限立即截断并关闭底层流，防止超大响应体触发 OOM。</li>
 * </ul>
 */
public class SafeOutboundHttpClient implements AutoCloseable {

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
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final TimeValue CONNECTION_TTL = TimeValue.ofSeconds(60);
    private static final Set<String> RESTRICTED_REQUEST_HEADERS = Set.of(
            "host", "content-length", "connection", "upgrade", "expect", "transfer-encoding"
    );

    /**
     * 当前线程前置校验绑定的 DNS 解析结果（在 {@link #execute(OutboundRequest)} 的 {@code try/finally} 内严格清理）。
     */
    private static final ThreadLocal<PinnedResolution> PINNED_RESOLUTION = new ThreadLocal<>();

    private final UrlSafetyValidator.HostResolver hostResolver;
    private final CloseableHttpClient strictExternalClient;
    private final CloseableHttpClient controlledEndpointClient;

    private record PinnedResolution(String normalizedHost, List<InetAddress> addresses) {}

    /**
     * 使用默认系统 DNS 解析器构造安全出站 HTTP 客户端。
     */
    public SafeOutboundHttpClient() {
        this(null);
    }

    /**
     * 使用自定义 DNS 解析器构造安全出站 HTTP 客户端（便于单元测试模拟 DNS Rebinding 场景）。
     *
     * @param hostResolver 自定义 DNS 解析器（传 {@code null} 时使用系统默认解析器）
     */
    public SafeOutboundHttpClient(UrlSafetyValidator.HostResolver hostResolver) {
        this.hostResolver = hostResolver;
        this.strictExternalClient = createSafeHttpClient(true, DEFAULT_CONNECT_TIMEOUT, hostResolver);
        this.controlledEndpointClient = createSafeHttpClient(false, DEFAULT_CONNECT_TIMEOUT, hostResolver);
    }

    /**
     * 构建内置 SSRF DNS 校验与连接绑定的 Apache {@link CloseableHttpClient}（禁用重定向、禁用重试、禁用 Cookie）。
     *
     * @param strictExternal 是否启用严格公网模式（{@code true} 拦截私有/回环网段；{@code false} 仅拦截云元数据/非法段）
     * @param connectTimeout 建连超时时间
     * @return 安全配置后的 {@link CloseableHttpClient}
     */
    public static CloseableHttpClient createSafeHttpClient(boolean strictExternal, Duration connectTimeout) {
        return createSafeHttpClient(strictExternal, connectTimeout, null);
    }

    /**
     * 构建内置 SSRF DNS 校验与连接绑定的 Apache {@link CloseableHttpClient}（支持注入自定义 DNS 解析器）。
     *
     * @param strictExternal 是否启用严格公网模式
     * @param connectTimeout 建连超时时间
     * @param hostResolver   自定义 DNS 解析器（传 {@code null} 时使用系统默认解析器）
     * @return 安全配置后的 {@link CloseableHttpClient}
     */
    public static CloseableHttpClient createSafeHttpClient(
            boolean strictExternal, Duration connectTimeout, UrlSafetyValidator.HostResolver hostResolver) {
        Duration effectiveConnect = connectTimeout != null && !connectTimeout.isNegative() && !connectTimeout.isZero()
                ? connectTimeout
                : DEFAULT_CONNECT_TIMEOUT;
        ConnectionConfig connConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(effectiveConnect))
                .setTimeToLive(CONNECTION_TTL)
                .build();
        PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(new SafePinnedDnsResolver(strictExternal, hostResolver))
                .setDefaultConnectionConfig(connConfig)
                .setMaxConnTotal(100)
                .setMaxConnPerRoute(20)
                .build();
        return HttpClients.custom()
                .setConnectionManager(connectionManager)
                .disableRedirectHandling()
                .disableCookieManagement()
                .disableAutomaticRetries()
                .build();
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
     * 校验目标 URL 安全性、绑定解析 IP 并执行受控出站 HTTP 请求。
     *
     * @param request 出站请求参数
     * @return 受字节上限保护的响应结果
     * @throws IOException          网络连接或读写异常
     * @throws InterruptedException 当前线程被主动中断（如任务取消）
     */
    public OutboundResponse execute(OutboundRequest request) throws IOException, InterruptedException {
        if (request == null) {
            // 出站请求参数不能为空
            throw BusinessException.of(CommonErrorCode.OUTBOUND_REQUEST_REQUIRED);
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("出站请求执行前线程已中断");
        }
        UrlSafetyValidator.ValidatedTarget target = request.strictExternal()
                ? UrlSafetyValidator.resolveExternalUrl(request.url(), hostResolver)
                : UrlSafetyValidator.resolveControlledEndpointUrl(request.url(), hostResolver);

        String normalizedMethod = (request.method() == null || request.method().isBlank())
                ? "GET"
                : request.method().trim().toUpperCase(Locale.ROOT);
        int effectiveTimeoutMs = clampTimeout(request.timeoutMs());
        int effectiveMaxBytes = clampMaxBytes(request.maxResponseBytes());

        HttpUriRequestBase httpReq = new HttpUriRequestBase(normalizedMethod, target.uri());
        httpReq.setConfig(RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.of(effectiveTimeoutMs, TimeUnit.MILLISECONDS))
                .setResponseTimeout(Timeout.of(effectiveTimeoutMs, TimeUnit.MILLISECONDS))
                .setRedirectsEnabled(false)
                .build());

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
                httpReq.setHeader(key.trim(), val);
            }
        }

        if (request.body() != null && !request.body().isEmpty()
                && !("GET".equals(normalizedMethod) || "HEAD".equals(normalizedMethod))) {
            httpReq.setEntity(new ByteArrayEntity(request.body().getBytes(StandardCharsets.UTF_8), null));
        }

        CloseableHttpClient client = request.strictExternal() ? strictExternalClient : controlledEndpointClient;
        PINNED_RESOLUTION.set(new PinnedResolution(target.host(), target.addresses()));
        try {
            return client.execute(httpReq, response -> {
                HttpEntity entity = response.getEntity();
                InputStream content = entity != null ? entity.getContent() : null;
                return readBoundedBody(response.getCode(), content, effectiveMaxBytes);
            });
        } catch (InterruptedIOException ex) {
            if (Thread.currentThread().isInterrupted()) {
                InterruptedException interrupted = new InterruptedException(ex.getMessage());
                interrupted.initCause(ex);
                throw interrupted;
            }
            throw ex;
        } finally {
            PINNED_RESOLUTION.remove();
        }
    }

    /**
     * 关闭底层 HTTP 连接池资源。
     *
     * @throws IOException 关闭异常
     */
    @Override
    public void close() throws IOException {
        IOException firstError = null;
        try {
            strictExternalClient.close();
        } catch (IOException ex) {
            firstError = ex;
        }
        try {
            controlledEndpointClient.close();
        } catch (IOException ex) {
            if (firstError != null) {
                firstError.addSuppressed(ex);
            } else {
                firstError = ex;
            }
        }
        if (firstError != null) {
            throw firstError;
        }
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

    /**
     * 建连期安全 DNS 解析器：优先返回前置校验已绑定的 IP 列表（消除二次解析 TOCTOU），
     * 未命中绑定时在建连现场强制执行 {@link UrlSafetyValidator#resolveAndValidateHost} 校验。
     */
    private static final class SafePinnedDnsResolver implements DnsResolver {

        private final boolean strictExternal;
        private final UrlSafetyValidator.HostResolver hostResolver;

        /**
         * 构造建连期安全 DNS 解析器。
         *
         * @param strictExternal 是否启用严格公网校验模式
         * @param hostResolver   底层主机名解析器
         */
        private SafePinnedDnsResolver(boolean strictExternal, UrlSafetyValidator.HostResolver hostResolver) {
            this.strictExternal = strictExternal;
            this.hostResolver = hostResolver;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            String normalized = UrlSafetyValidator.normalizeHost(host);
            PinnedResolution pinned = PINNED_RESOLUTION.get();
            if (pinned != null && pinned.normalizedHost().equals(normalized)) {
                return pinned.addresses().toArray(InetAddress[]::new);
            }
            return UrlSafetyValidator.resolveAndValidateHost(host, strictExternal, hostResolver);
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            return host;
        }
    }
}
