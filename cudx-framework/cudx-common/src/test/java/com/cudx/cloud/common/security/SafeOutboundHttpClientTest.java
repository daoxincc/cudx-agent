package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SafeOutboundHttpClient} SSRF 拦阻、DNS 校验与连接 IP 绑定、禁重定向与响应体上限截断单元测试。
 */
class SafeOutboundHttpClientTest {

    private final SafeOutboundHttpClient client = new SafeOutboundHttpClient();

    @Test
    @DisplayName("严格公网模式拒绝回环与云元数据地址，受控模式同样拒绝云元数据与非法协议")
    void execute_blocksUnsafeUrlsBeforeNetworkIo() {
        SafeOutboundHttpClient.OutboundRequest loopbackStrict = new SafeOutboundHttpClient.OutboundRequest(
                "http://127.0.0.1:8080/internal", "GET", Map.of(), null, 5000, true, 1024);
        assertThrows(BusinessException.class, () -> client.execute(loopbackStrict));

        SafeOutboundHttpClient.OutboundRequest metadataControlled = new SafeOutboundHttpClient.OutboundRequest(
                "http://169.254.169.254/latest/meta-data/", "GET", Map.of(), null, 5000, false, 1024);
        assertThrows(BusinessException.class, () -> client.execute(metadataControlled));

        SafeOutboundHttpClient.OutboundRequest aliyunMetadata = new SafeOutboundHttpClient.OutboundRequest(
                "http://100.100.100.200/latest/meta-data/", "GET", Map.of(), null, 5000, false, 1024);
        assertThrows(BusinessException.class, () -> client.execute(aliyunMetadata));

        SafeOutboundHttpClient.OutboundRequest fileScheme = new SafeOutboundHttpClient.OutboundRequest(
                "file:///etc/passwd", "GET", Map.of(), null, 5000, false, 1024);
        assertThrows(BusinessException.class, () -> client.execute(fileScheme));
    }

    @Test
    @DisplayName("流式读取响应体严格按上限截断，防止超大响应导致 OOM")
    void readBoundedBody_truncatesSafely() throws Exception {
        byte[] payload = "0123456789ABCDEF".getBytes(StandardCharsets.UTF_8);
        SafeOutboundHttpClient.OutboundResponse bounded = SafeOutboundHttpClient.readBoundedBody(
                200, new ByteArrayInputStream(payload), 10);
        assertEquals(200, bounded.statusCode());
        assertEquals("0123456789", bounded.body());
        assertTrue(bounded.truncated());

        SafeOutboundHttpClient.OutboundResponse full = SafeOutboundHttpClient.readBoundedBody(
                200, new ByteArrayInputStream(payload), 64);
        assertEquals("0123456789ABCDEF", full.body());
        assertFalse(full.truncated());
    }

    @Test
    @DisplayName("受控模式直连本地模拟服务时不跟随 302 重定向且正确按字节上限截断")
    void execute_doesNotFollowRedirectsAndEnforcesLimit() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data/");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/large", exchange -> {
            byte[] data = "A".repeat(4096).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(data);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            SafeOutboundHttpClient.OutboundRequest redirectReq = new SafeOutboundHttpClient.OutboundRequest(
                    "http://127.0.0.1:" + port + "/redirect", "GET", Map.of(), null, 5000, false, 2048);
            SafeOutboundHttpClient.OutboundResponse redirectResp = client.execute(redirectReq);
            assertEquals(302, redirectResp.statusCode());

            SafeOutboundHttpClient.OutboundRequest largeReq = new SafeOutboundHttpClient.OutboundRequest(
                    "http://127.0.0.1:" + port + "/large", "GET", Map.of(), null, 5000, false, 1024);
            SafeOutboundHttpClient.OutboundResponse largeResp = client.execute(largeReq);
            assertEquals(200, largeResp.statusCode());
            assertEquals(1024, largeResp.body().length());
            assertTrue(largeResp.truncated());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("DNS Rebinding 场景：单次解析校验通过后直接绑定至 TCP 连接，不触发二次 DNS 解析且保留原始 Host 头")
    void execute_pinsValidatedIpToSocketConnectionPreventingDnsRebinding() throws Exception {
        AtomicReference<String> receivedHostHeader = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ping", exchange -> {
            receivedHostHeader.set(exchange.getRequestHeaders().getFirst("Host"));
            byte[] data = "pinned-ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(data);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            AtomicInteger dnsCalls = new AtomicInteger(0);
            UrlSafetyValidator.HostResolver rebindingResolver = host -> {
                if (dnsCalls.incrementAndGet() == 1) {
                    return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
                }
                // 模拟攻击者 TTL=0 第二次解析重绑定至云元数据 IP
                return new InetAddress[]{InetAddress.getByName("169.254.169.254")};
            };

            try (SafeOutboundHttpClient pinnedClient = new SafeOutboundHttpClient(rebindingResolver)) {
                SafeOutboundHttpClient.OutboundRequest req = new SafeOutboundHttpClient.OutboundRequest(
                        "http://rebind.demo.example:" + port + "/ping",
                        "GET",
                        Map.of(),
                        null,
                        5000,
                        false,
                        2048
                );
                SafeOutboundHttpClient.OutboundResponse resp = pinnedClient.execute(req);
                assertEquals(200, resp.statusCode());
                assertEquals("pinned-ok", resp.body());
                // 全程仅发生 1 次 DNS 解析，建连直接复用校验通过的 127.0.0.1
                assertEquals(1, dnsCalls.get());
                // HTTP Host 头完整保留原始域名与端口（支持虚拟主机与 HTTPS SNI）
                assertEquals("rebind.demo.example:" + port, receivedHostHeader.get());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("通过工厂创建的 HttpClient 在建连期 DnsResolver 实时拦截内网/回环与元数据地址")
    void createSafeHttpClient_enforcesDnsValidationAtConnectTime() throws Exception {
        UrlSafetyValidator.HostResolver evilExternalResolver =
                host -> new InetAddress[]{InetAddress.getByName("127.0.0.1")};
        try (CloseableHttpClient strictClient = SafeOutboundHttpClient.createSafeHttpClient(
                true, Duration.ofSeconds(3), evilExternalResolver)) {
            assertThrows(BusinessException.class, () ->
                    strictClient.execute(new HttpGet("http://evil.external.example/secret"), response -> response.getCode()));
        }
    }
}
