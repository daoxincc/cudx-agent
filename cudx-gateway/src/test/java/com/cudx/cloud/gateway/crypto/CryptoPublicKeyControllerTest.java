package com.cudx.cloud.gateway.crypto;

import com.cudx.cloud.common.api.R;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

/** 公钥下发路由、返回模型和响应式错误传播测试。 */
@SpringBootTest(classes = CryptoPublicKeyController.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.cloud.nacos.config.enabled=false", "spring.cloud.nacos.discovery.enabled=false"})
class CryptoPublicKeyControllerTest {

    @Autowired
    private CryptoPublicKeyController controller;

    @MockitoBean
    private GatewayRsaKeyManager manager;

    /** 校验前端读取的四个字段在 HTTP 响应中的名称和位置。 */
    @Test
    void returnsPublicMetadata() {
        var expected = new CryptoPublicKeyResponse("kid-1", "algorithm", "encoded", "pem");
        when(manager.getPublicKey()).thenReturn(Mono.just(expected));
        var response = WebTestClient.bindToController(controller).build().get().uri("/api/v1/crypto/public-key")
                .exchange().expectStatus().isOk()
                .expectBody(new ParameterizedTypeReference<R<CryptoPublicKeyResponse>>() { })
                .returnResult().getResponseBody();
        assertNotNull(response);
        assertEquals(expected, response.data());
    }

    /** 上游异常应交由统一异常处理器处理。 */
    @Test
    void propagatesFailure() {
        var failure = new IllegalStateException("模拟读取失败");
        when(manager.getPublicKey()).thenReturn(Mono.error(failure));
        assertSame(failure, assertThrows(
                IllegalStateException.class, () -> controller.getPublicKey().block()));
    }
}
