package com.cudx.cloud.gateway.crypto;

import com.cudx.cloud.common.security.CryptoHeaderConstants;
import com.cudx.cloud.gateway.filter.SkyWalkingTraceIdGlobalFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link RequestFieldDecryptGlobalFilter} 字段级自动解密、嵌套路径、头剥离与失败返回 400 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RequestFieldDecryptGlobalFilterTest {

    @Mock
    private GatewayRsaKeyManager keyManager;

    private GatewayCryptoProperties properties;
    private RequestFieldDecryptGlobalFilter filter;

    @BeforeEach
    void setUp() {
        properties = new GatewayCryptoProperties();
        properties.setEnabled(true);
        filter = new RequestFieldDecryptGlobalFilter(properties, keyManager, new ObjectMapper());
    }

    @Test
    @DisplayName("普通请求、禁用开关、非 JSON 与空请求体直接透传并剥离加密头")
    void filter_bypassesNonEncryptedOrNonJsonRequests() {
        GatewayFilterChain passChain = ex -> Mono.empty();

        // 1. 无 X-Encrypt-Fields 直接放行
        MockServerWebExchange plainEx = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/demo").build());
        filter.filter(plainEx, passChain).block();

        // 2. 禁用开关直接放行
        properties.setEnabled(false);
        MockServerWebExchange disabledEx = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/login")
                        .header(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS, "password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{}"));
        filter.filter(disabledEx, passChain).block();
        properties.setEnabled(true);

        // 3. 非 JSON 请求剥离 X-Encrypt-* 头
        AtomicReference<MockServerWebExchange> seen = new AtomicReference<>();
        MockServerWebExchange textEx = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/text")
                        .header(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS, "password")
                        .contentType(MediaType.TEXT_PLAIN)
                        .body("plain"));
        filter.filter(textEx, ex -> {
            assertFalse(ex.getRequest().getHeaders().containsHeader(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS));
            return Mono.empty();
        }).block();

        // 4. 空 JSON 请求体直接剥离头放行
        MockServerWebExchange emptyEx = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/empty")
                        .header(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS, "password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .build());
        filter.filter(emptyEx, passChain).block();
        assertTrue(filter.getOrder() < 0);
    }

    @Test
    @DisplayName("成功解密顶层与嵌套点号路径密文字段，剥离协议头并重写请求体")
    void filter_decryptsTopLevelAndNestedFields() {
        when(keyManager.decryptValue("ENC:RSA:pwd-cipher", "kid-1")).thenReturn(Mono.just("secret-123"));
        when(keyManager.decryptValue("ENC:RSA:key-cipher", "kid-1")).thenReturn(Mono.just("sk-live-999"));

        String rawJson = "{\"username\":\"alice\",\"password\":\"ENC:RSA:pwd-cipher\",\"credentials\":{\"apiKey\":\"ENC:RSA:key-cipher\",\"plain\":\"ok\"}}";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/models")
                        .header(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS, "password, credentials.apiKey, missing.field")
                        .header(CryptoHeaderConstants.HEADER_ENCRYPT_KEY_ID, "kid-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(rawJson));

        AtomicReference<String> forwardedBody = new AtomicReference<>();
        filter.filter(exchange, ex -> {
            assertFalse(ex.getRequest().getHeaders().containsHeader(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS));
            assertFalse(ex.getRequest().getHeaders().containsHeader(CryptoHeaderConstants.HEADER_ENCRYPT_KEY_ID));
            return DataBufferUtils.join(ex.getRequest().getBody())
                    .doOnNext(buf -> {
                        byte[] bytes = new byte[buf.readableByteCount()];
                        buf.read(bytes);
                        DataBufferUtils.release(buf);
                        forwardedBody.set(new String(bytes, StandardCharsets.UTF_8));
                    })
                    .then();
        }).block();

        assertNotNull(forwardedBody.get());
        assertTrue(forwardedBody.get().contains("secret-123"));
        assertTrue(forwardedBody.get().contains("sk-live-999"));
        assertFalse(forwardedBody.get().contains("ENC:RSA:"));
    }

    @Test
    @DisplayName("非 JSON 文本或私钥解密异常时返回 400 与 X-Crypto-Key-Invalid 响应头")
    void filter_returns400WithInvalidKeyHeaderOnDecryptError() {
        // 1. 非法 JSON 请求体
        MockServerWebExchange badJsonEx = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/login")
                        .header(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS, "password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{bad-json"));
        badJsonEx.getAttributes().put(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID, "trace-xyz");
        filter.filter(badJsonEx, ex -> Mono.empty()).block();
        assertEquals(HttpStatus.BAD_REQUEST, badJsonEx.getResponse().getStatusCode());
        assertEquals("true", badJsonEx.getResponse().getHeaders().getFirst(CryptoHeaderConstants.HEADER_CRYPTO_KEY_INVALID));

        // 2. 密钥管理器解密抛 CryptoDecryptException
        when(keyManager.decryptValue(any(), any()))
                .thenReturn(Mono.error(new GatewayRsaKeyManager.CryptoDecryptException("expired", null)));
        MockServerWebExchange expiredEx = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/login")
                        .header(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS, "password")
                        .header(CryptoHeaderConstants.HEADER_ENCRYPT_KEY_ID, "old-kid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"password\":\"ENC:RSA:xxx\"}"));
        filter.filter(expiredEx, ex -> Mono.empty()).block();
        assertEquals(HttpStatus.BAD_REQUEST, expiredEx.getResponse().getStatusCode());
    }
}
