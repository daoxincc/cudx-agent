package com.cudx.cloud.common.config;

import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.common.security.SafeRestClientFactory;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.loadbalancer.LoadBalancerInterceptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.HttpServiceGroupConfigurer;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link ServiceClientConfig}、{@link SafeRestClientFactory} 与 {@link SafeOutboundHttpClient} 扩展单元测试。
 */
class ServiceClientAndSecurityExtendedTest {

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        AuditRequestContextHolder.clear();
    }

    @Test
    @DisplayName("ServiceClientConfig 自动透传用户上下文、审计链路头并附加内部 HMAC 签名")
    @SuppressWarnings("unchecked")
    void serviceClientConfig_propagatesUserAuditAndHmacHeaders() throws Exception {
        ServiceClientConfig config = new ServiceClientConfig();
        ObjectProvider<LoadBalancerInterceptor> lbProvider = mock(ObjectProvider.class);
        ObjectProvider<InternalAuthSigner> signerProvider = mock(ObjectProvider.class);
        InternalAuthSigner signer = new InternalAuthSigner(true, "unit-test-internal-hmac-secret-key-2026", 60L, Clock.systemUTC());
        when(signerProvider.getIfAvailable()).thenReturn(signer);

        RestClientHttpServiceGroupConfigurer configurer = config.internalServiceConfigurer(lbProvider, signerProvider);
        HttpServiceGroupConfigurer.Groups<RestClient.Builder> groups = mock(HttpServiceGroupConfigurer.Groups.class);
        when(groups.filterByName("internal-services")).thenReturn(groups);

        List<ClientHttpRequestInterceptor> captured = new ArrayList<>();
        RestClient.Builder fakeBuilder = mock(RestClient.Builder.class);
        when(fakeBuilder.requestInterceptor(any())).thenAnswer(inv -> {
            captured.add(inv.getArgument(0));
            return fakeBuilder;
        });
        org.mockito.Mockito.doAnswer(inv -> {
            HttpServiceGroupConfigurer.ClientCallback<RestClient.Builder> cb = inv.getArgument(0);
            cb.withClient(null, fakeBuilder);
            return null;
        }).when(groups).forEachClient(any(HttpServiceGroupConfigurer.ClientCallback.class));

        configurer.configureGroups(groups);
        assertEquals(1, captured.size());

        UserContextHolder.set(new UserContext(
                "u1", "alice", "t1",
                Set.of("ADMIN"), Set.of("sys:read"), true,
                UUID.randomUUID().toString(), "HQ", DataScopeType.ALL, Set.of("org-1")
        ));
        AuditRequestContextHolder.set(new AuditRequestContext("trace-1", "sess-1", "10.0.0.1", "/api/v1/test"));

        HttpHeaders headers = new HttpHeaders();
        HttpRequest req = mock(HttpRequest.class);
        when(req.getHeaders()).thenReturn(headers);
        ClientHttpRequestExecution exec = mock(ClientHttpRequestExecution.class);
        when(exec.execute(any(), any())).thenReturn(mock(ClientHttpResponse.class));

        captured.getFirst().intercept(req, new byte[0], exec);

        assertEquals("u1", headers.getFirst(AuthHeaderConstants.HEADER_USER_ID));
        assertEquals("t1", headers.getFirst(AuthHeaderConstants.HEADER_TENANT_ID));
        assertEquals("trace-1", headers.getFirst(AuthHeaderConstants.HEADER_TRACE_ID));
        assertNotNull(headers.getFirst(AuthHeaderConstants.HEADER_INTERNAL_SIG));
    }

    @Test
    @DisplayName("SafeRestClientFactory 与 SafeOutboundHttpClient 支持 POST、自定义头与参数夹紧")
    void safeOutboundAndRestClientFactory_handlePostAndClamping() throws Exception {
        assertEquals(SafeOutboundHttpClient.DEFAULT_TIMEOUT_MS, SafeOutboundHttpClient.clampTimeout(0));
        assertEquals(SafeOutboundHttpClient.MIN_TIMEOUT_MS, SafeOutboundHttpClient.clampTimeout(100));
        assertEquals(SafeOutboundHttpClient.MAX_TIMEOUT_MS, SafeOutboundHttpClient.clampTimeout(999_999));
        assertEquals(SafeOutboundHttpClient.DEFAULT_MAX_RESPONSE_BYTES, SafeOutboundHttpClient.clampMaxBytes(0));
        assertEquals(1024, SafeOutboundHttpClient.clampMaxBytes(10));
        assertEquals(SafeOutboundHttpClient.HARD_MAX_RESPONSE_BYTES, SafeOutboundHttpClient.clampMaxBytes(99_999_999));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String resp = exchange.getRequestMethod() + ":" + new String(body, StandardCharsets.UTF_8);
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            try (SafeOutboundHttpClient client = new SafeOutboundHttpClient()) {
                SafeOutboundHttpClient.OutboundRequest postReq = SafeOutboundHttpClient.OutboundRequest.of(
                        "http://127.0.0.1:" + port + "/echo",
                        "POST",
                        Map.of("X-Custom", "v1", "Host", "ignored.evil", "Content-Type", "text/plain"),
                        "hello"
                );
                SafeOutboundHttpClient.OutboundResponse resp = client.execute(postReq);
                assertEquals(200, resp.statusCode());
                assertEquals("POST:hello", resp.body());
            }

            RestClient rc = SafeRestClientFactory.create(false, Duration.ofSeconds(3), Duration.ofSeconds(5));
            String rcResp = rc.post().uri("http://127.0.0.1:" + port + "/echo").body("world").retrieve().body(String.class);
            assertTrue(rcResp != null && rcResp.contains("world"));
            assertNotNull(SafeRestClientFactory.create(true));
        } finally {
            server.stop(0);
        }
    }
}
