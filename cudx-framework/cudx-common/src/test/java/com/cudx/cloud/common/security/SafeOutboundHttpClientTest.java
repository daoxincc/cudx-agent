package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SafeOutboundHttpClient} SSRF 拦阻、禁重定向与响应体上限截断单元测试。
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
}
