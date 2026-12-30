package com.cudx.cloud.common.security;

import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * 安全出站 {@link RestClient} 工厂。
 * <p>
 * 底层复用 {@link SafeOutboundHttpClient#createSafeHttpClient(boolean, Duration)} 创建的 Apache HttpClient 5 实例，
 * 在 TCP 建连期通过自定义 {@code DnsResolver} 强制执行 SSRF DNS 校验与 IP 连接绑定，并禁用 3xx 自动重定向，
 * 供需要直接以 {@link RestClient} 访问动态外部/受控端点的微服务使用（如模型推理端点、自定义精排端点等）。
 */
public final class SafeRestClientFactory {

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);

    /** 私有构造器，禁止外部实例化 */
    private SafeRestClientFactory() {
    }

    /**
     * 创建绑定 SSRF DNS 校验与连接池的安全 {@link RestClient}。
     *
     * @param strictExternal 是否启用严格公网模式（{@code true} 拦截内网/回环；{@code false} 仅拦截云元数据/非法段）
     * @return 安全配置后的 {@link RestClient}
     */
    public static RestClient create(boolean strictExternal) {
        return create(strictExternal, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT);
    }

    /**
     * 创建绑定 SSRF DNS 校验与指定超时的安全 {@link RestClient}。
     *
     * @param strictExternal 是否启用严格公网模式
     * @param connectTimeout 建连超时时间
     * @param readTimeout    读取超时时间
     * @return 安全配置后的 {@link RestClient}
     */
    public static RestClient create(boolean strictExternal, Duration connectTimeout, Duration readTimeout) {
        Duration effectiveConnect = connectTimeout != null ? connectTimeout : DEFAULT_CONNECT_TIMEOUT;
        Duration effectiveRead = readTimeout != null ? readTimeout : DEFAULT_READ_TIMEOUT;
        CloseableHttpClient httpClient = SafeOutboundHttpClient.createSafeHttpClient(strictExternal, effectiveConnect);
        HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(effectiveRead);
        return RestClient.builder()
                .requestFactory(factory)
                .build();
    }
}
