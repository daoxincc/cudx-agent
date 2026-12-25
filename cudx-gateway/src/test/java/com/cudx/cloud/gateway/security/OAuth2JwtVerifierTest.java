package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.security.JwtTokenUtil;
import com.cudx.cloud.common.security.OAuth2SessionConstants;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.client.loadbalancer.reactive.ReactorLoadBalancerExchangeFilterFunction;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link OAuth2JwtVerifier} RS256 JWKS 拉取验签、Redis 活跃会话校验与 HS256 兼容单元测试。
 */
@ExtendWith(MockitoExtension.class)
class OAuth2JwtVerifierTest {

    private static final String LEGACY_SECRET = "cudx-gateway-unit-test-legacy-hs256-secret-key-2026";

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    private HttpServer jwksServer;
    private RSAKey rsaKey;
    private OAuth2JwtVerifier verifier;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        rsaKey = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .keyID("test-kid-1")
                .build();

        String jwksJson = new JWKSet(rsaKey.toPublicJWK()).toString();
        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/oauth2/jwks", exchange -> {
            byte[] body = jwksJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        jwksServer.start();

        // 真实透传过滤器，直接访问本地回环随机端口 JWKS 服务
        ReactorLoadBalancerExchangeFilterFunction passthroughLb =
                new ReactorLoadBalancerExchangeFilterFunction(null, List.of()) {
                    @Override
                    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
                        return next.exchange(request);
                    }
                };

        String jwksUri = "http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/oauth2/jwks";
        verifier = new OAuth2JwtVerifier(passthroughLb, redisTemplate, jwksUri, LEGACY_SECRET);
    }

    @AfterEach
    void tearDown() {
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
    }

    @Test
    void verify_validatesRs256ViaJwksAndChecksRedisSession() throws Exception {
        assertNull(verifier.verify(null).block());
        assertNull(verifier.verify("not-a-jwt").block());

        String activeToken = signRs256("jti-active", Instant.now().plusSeconds(600));
        when(redisTemplate.hasKey(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-active"))
                .thenReturn(Mono.just(true));

        JwtTokenUtil.JwtClaims claims = verifier.verify(activeToken).block();
        assertNotNull(claims);
        assertEquals("u-100", claims.userId());
        assertEquals("alice", claims.username());
        assertEquals("tenant-a", claims.tenantId());
        assertTrue(claims.isAdmin());
        assertEquals(List.of("ADMIN"), claims.roles());

        // 已登出（Redis 中 jti 不存在）应被拒绝
        String revokedToken = signRs256("jti-revoked", Instant.now().plusSeconds(600));
        when(redisTemplate.hasKey(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-revoked"))
                .thenReturn(Mono.just(false));
        assertNull(verifier.verify(revokedToken).block());

        // 过期令牌应被拒绝
        String expiredToken = signRs256("jti-expired", Instant.now().minusSeconds(60));
        assertNull(verifier.verify(expiredToken).block());
    }

    @Test
    void verify_supportsLegacyHs256AndRedisErrorFallback() throws Exception {
        String legacyJwt = JwtTokenUtil.generateToken(
                new JwtTokenUtil.JwtIssueRequest(
                        LEGACY_SECRET, "u-legacy", "legacyUser", "旧用户", "default",
                        List.of("USER"), List.of("sys:read"), false, 600L
                )
        );
        JwtTokenUtil.JwtClaims legacyClaims = verifier.verify(legacyJwt).block();
        assertNotNull(legacyClaims);
        assertEquals("legacyUser", legacyClaims.username());

        // Redis 异常时默认 Fail-Open 降级放行已通过 RS256 验签的令牌
        String fallbackToken = signRs256("jti-redis-err", Instant.now().plusSeconds(600));
        when(redisTemplate.hasKey(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-redis-err"))
                .thenReturn(Mono.error(new RuntimeException("redis timeout")));
        assertNotNull(verifier.verify(fallbackToken).block());
    }

    @Test
    void verify_enforcesRedisTimeoutAndConfigurableFailClosedPolicy() throws Exception {
        ReactorLoadBalancerExchangeFilterFunction passthroughLb =
                new ReactorLoadBalancerExchangeFilterFunction(null, List.of()) {
                    @Override
                    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
                        return next.exchange(request);
                    }
                };
        String jwksUri = "http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/oauth2/jwks";

        // 1. Fail-Closed 策略：Redis 异常或挂起超时时必须拒绝令牌
        OAuth2JwtProperties failClosedProps = new OAuth2JwtProperties();
        failClosedProps.setJwksUri(jwksUri);
        failClosedProps.setSessionRedisTimeoutMs(150L);
        failClosedProps.setSessionRedisFailOpen(false);
        OAuth2JwtVerifier failClosedVerifier = new OAuth2JwtVerifier(passthroughLb, redisTemplate, failClosedProps, LEGACY_SECRET);

        String timeoutToken = signRs256("jti-timeout-closed", Instant.now().plusSeconds(600));
        when(redisTemplate.hasKey(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-timeout-closed"))
                .thenReturn(Mono.never());
        assertNull(failClosedVerifier.verify(timeoutToken).block());

        // 2. Fail-Open 策略：Redis 挂起时快速超时（150ms）并放行已验签令牌，不拖垮网关
        OAuth2JwtProperties failOpenProps = new OAuth2JwtProperties();
        failOpenProps.setJwksUri(jwksUri);
        failOpenProps.setSessionRedisTimeoutMs(150L);
        failOpenProps.setSessionRedisFailOpen(true);
        OAuth2JwtVerifier failOpenVerifier = new OAuth2JwtVerifier(passthroughLb, redisTemplate, failOpenProps, LEGACY_SECRET);

        String openTimeoutToken = signRs256("jti-timeout-open", Instant.now().plusSeconds(600));
        when(redisTemplate.hasKey(OAuth2SessionConstants.REDIS_SESSION_PREFIX + "jti-timeout-open"))
                .thenReturn(Mono.never());
        assertNotNull(failOpenVerifier.verify(openTimeoutToken).block());
    }

    private String signRs256(String jti, Instant exp) throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-kid-1").build(),
                new JWTClaimsSet.Builder()
                        .jwtID(jti)
                        .subject("u-100")
                        .claim("username", "alice")
                        .claim("nickname", "爱丽丝")
                        .claim("tenantId", "tenant-a")
                        .claim("roles", "ADMIN")
                        .claim("perms", "sys:user:list,wf:def:manage")
                        .claim("admin", true)
                        .claim("orgId", "org-1")
                        .claim("orgCode", "ROOT")
                        .claim("dataScope", "ALL")
                        .issueTime(new Date())
                        .expirationTime(Date.from(exp))
                        .build()
        );
        jwt.sign(new RSASSASigner(rsaKey));
        return jwt.serialize();
    }
}
