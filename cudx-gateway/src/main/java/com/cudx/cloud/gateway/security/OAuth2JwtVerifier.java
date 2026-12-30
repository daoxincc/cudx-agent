package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.JwtTokenUtil;
import com.cudx.cloud.common.security.OAuth2SessionConstants;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.reactive.ReactorLoadBalancerExchangeFilterFunction;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 网关响应式 OAuth2 JWT 校验器：
 * <ol>
 *   <li>支持标准 RS256 非对称签名验签，自动从 {@code cudx-auth-service} 的 {@code /oauth2/jwks} 端点拉取并缓存公钥；</li>
 *   <li>实时查询 Redis 活跃会话键 {@code cudx:auth:session:<jti>}，实现登出即失效与强制踢人即时生效；</li>
 *   <li>兼容历史 HS256 令牌解析，保障平滑升级。</li>
 * </ol>
 */
@Slf4j
@Component
public class OAuth2JwtVerifier {

    private static final long JWKS_REFRESH_COOLDOWN_MS = 5_000L;
    private static final long MIN_REDIS_TIMEOUT_MS = 100L;
    private static final long MAX_REDIS_TIMEOUT_MS = 10_000L;

    private final WebClient webClient;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final String jwksUri;
    private final String legacyJwtSecret;
    private final Duration sessionRedisTimeout;
    private final boolean sessionRedisFailOpen;

    private final Map<String, RSAPublicKey> publicKeyCache = new ConcurrentHashMap<>();
    private final AtomicLong lastJwksRefreshMs = new AtomicLong(0L);
    private final AtomicReference<Mono<Void>> inFlightRefresh = new AtomicReference<>();

    /**
     * Spring 自动装配构造方法，注入负载均衡过滤器、响应式 Redis 模板与 OAuth2 降级策略配置。
     *
     * @param lbFunction      Spring Cloud 响应式负载均衡过滤器
     * @param redisTemplate   响应式 Redis 字符串模板
     * @param properties      OAuth2 JWT 与会话降级配置属性
     * @param legacyJwtSecret 兼容旧版 HS256 密钥
     */
    @Autowired
    public OAuth2JwtVerifier(
            ReactorLoadBalancerExchangeFilterFunction lbFunction,
            ReactiveStringRedisTemplate redisTemplate,
            OAuth2JwtProperties properties,
            @Value("${cudx.auth.jwt-secret:" + AuthHeaderConstants.DEFAULT_JWT_SECRET + "}") String legacyJwtSecret
    ) {
        OAuth2JwtProperties effective = properties != null ? properties : new OAuth2JwtProperties();
        this.webClient = WebClient.builder().filter(lbFunction).build();
        this.redisTemplate = redisTemplate;
        this.jwksUri = effective.getJwksUri();
        this.legacyJwtSecret = legacyJwtSecret;
        long clampedTimeout = Math.max(MIN_REDIS_TIMEOUT_MS,
                Math.min(effective.getSessionRedisTimeoutMs(), MAX_REDIS_TIMEOUT_MS));
        this.sessionRedisTimeout = Duration.ofMillis(clampedTimeout);
        this.sessionRedisFailOpen = effective.isSessionRedisFailOpen();
    }

    /**
     * 兼容构造方法（默认 Fail-Open 且 Redis 超时 1500ms，便于现有单元测试调用）。
     *
     * @param lbFunction      Spring Cloud 响应式负载均衡过滤器
     * @param redisTemplate   响应式 Redis 字符串模板
     * @param jwksUri         OAuth2 JWKS 公钥端点地址
     * @param legacyJwtSecret 兼容旧版 HS256 密钥
     */
    public OAuth2JwtVerifier(
            ReactorLoadBalancerExchangeFilterFunction lbFunction,
            ReactiveStringRedisTemplate redisTemplate,
            String jwksUri,
            String legacyJwtSecret
    ) {
        this(lbFunction, redisTemplate, buildDefaultProperties(jwksUri), legacyJwtSecret);
    }

    /**
     * 基于指定的 JWKS 端点地址构造默认 OAuth2 JWT 校验配置（兼容单测快捷构造）。
     *
     * @param jwksUri JWKS 公钥集地址
     * @return 默认配置对象
     */
    private static OAuth2JwtProperties buildDefaultProperties(String jwksUri) {
        OAuth2JwtProperties props = new OAuth2JwtProperties();
        if (jwksUri != null && !jwksUri.isBlank()) {
            props.setJwksUri(jwksUri);
        }
        return props;
    }

    /**
     * 响应式校验 Bearer 令牌（RS256 JWKS 验签 + Redis 活跃会话校验，兼容量子平滑过渡的 HS256）。
     *
     * @param token 原始 JWT 字符串
     * @return 校验通过时发射 {@link JwtTokenUtil.JwtClaims}，无效或已撤销时发射空 {@link Mono}
     */
    public Mono<JwtTokenUtil.JwtClaims> verify(String token) {
        if (token == null || token.isBlank()) {
            return Mono.empty();
        }
        SignedJWT signedJwt;
        try {
            signedJwt = SignedJWT.parse(token);
        } catch (Exception ex) {
            log.debug("解析 Bearer JWT 令牌失败：{}", ex.getMessage());
            return Mono.empty();
        }

        if (JWSAlgorithm.HS256.equals(signedJwt.getHeader().getAlgorithm())) {
            Optional<JwtTokenUtil.JwtClaims> legacy = JwtTokenUtil.parseAndVerify(token, legacyJwtSecret);
            return legacy.map(Mono::just).orElseGet(Mono::empty);
        }

        if (!JWSAlgorithm.RS256.equals(signedJwt.getHeader().getAlgorithm())) {
            return Mono.empty();
        }

        String kid = signedJwt.getHeader().getKeyID();
        return resolvePublicKey(kid)
                .flatMap(publicKey -> verifyRs256AndSession(signedJwt, publicKey));
    }

    /**
     * 使用指定 RSA 公钥验证签名与有效期，并校验 Redis 中的 {@code jti} 活跃会话状态。
     *
     * @param signedJwt 已解析的 JWT 对象
     * @param publicKey RSA 公钥
     * @return 校验通过发射声明对象，否则发射空 {@link Mono}
     */
    private Mono<JwtTokenUtil.JwtClaims> verifyRs256AndSession(SignedJWT signedJwt, RSAPublicKey publicKey) {
        try {
            if (!signedJwt.verify(new RSASSAVerifier(publicKey))) {
                return Mono.empty();
            }
            JWTClaimsSet claimsSet = signedJwt.getJWTClaimsSet();
            Date exp = claimsSet.getExpirationTime();
            if (exp == null || Instant.now().isAfter(exp.toInstant())) {
                return Mono.empty();
            }
            String jti = claimsSet.getJWTID();
            JwtTokenUtil.JwtClaims mapped = mapClaims(claimsSet);
            if (jti == null || jti.isBlank()) {
                return Mono.just(mapped);
            }
            String sessionKey = OAuth2SessionConstants.REDIS_SESSION_PREFIX + jti;
            return redisTemplate.hasKey(sessionKey)
                    .timeout(sessionRedisTimeout)
                    .onErrorResume(ex -> {
                        // Redis 不可用或超时时按安全基线策略决定放行已验签令牌还是 Fail-Closed 拒绝
                        if (sessionRedisFailOpen) {
                            log.warn("Redis 会话校验失败或超时（fail-open，放行已验签 RS256 令牌），jti={}：{}",
                                    jti, ex.getMessage());
                            return Mono.just(true);
                        }
                        log.warn("Redis 会话校验失败或超时（fail-closed，拒绝令牌），jti={}：{}",
                                jti, ex.getMessage());
                        return Mono.just(false);
                    })
                    .flatMap(active -> Boolean.TRUE.equals(active) ? Mono.just(mapped) : Mono.empty());
        } catch (Exception ex) {
            log.debug("RS256 JWT 签名或会话校验失败：{}", ex.getMessage());
            return Mono.empty();
        }
    }

    /**
     * 按 {@code kid} 从本地缓存获取公钥，未命中时触发带冷却防抖的 JWKS 远程刷新。
     *
     * @param kid 密钥标识
     * @return RSA 公钥或空 {@link Mono}
     */
    private Mono<RSAPublicKey> resolvePublicKey(String kid) {
        RSAPublicKey cached = pickKey(kid);
        if (cached != null) {
            return Mono.just(cached);
        }
        return refreshJwks().then(Mono.defer(() -> {
            RSAPublicKey refreshed = pickKey(kid);
            return refreshed != null ? Mono.just(refreshed) : Mono.empty();
        }));
    }

    /**
     * 从缓存中按 {@code kid} 选取公钥；若 {@code kid} 为空则返回任意可用公钥。
     *
     * @param kid 密钥标识
     * @return RSA 公钥或 {@code null}
     */
    private RSAPublicKey pickKey(String kid) {
        if (kid != null && !kid.isBlank()) {
            return publicKeyCache.get(kid);
        }
        return publicKeyCache.values().stream().findFirst().orElse(null);
    }

    /**
     * 从 {@code cudx-auth-service} 的 {@code /oauth2/jwks} 端点单飞拉取最新公钥集。
     * <p>
     * 并发请求共享同一个在途 {@link Mono}，避免首次启动公钥缓存为空时后续并发请求直接误判 401。
     *
     * @return 完成信号
     */
    private Mono<Void> refreshJwks() {
        long now = System.currentTimeMillis();
        if (!publicKeyCache.isEmpty() && now - lastJwksRefreshMs.get() < JWKS_REFRESH_COOLDOWN_MS) {
            return Mono.empty();
        }
        Mono<Void> existing = inFlightRefresh.get();
        if (existing != null) {
            return existing;
        }
        Mono<Void> created = webClient.get()
                .uri(jwksUri)
                .retrieve()
                .bodyToMono(String.class)
                .doOnNext(this::parseAndCacheJwks)
                .onErrorResume(ex -> {
                    log.warn("从 {} 拉取 JWKS 公钥集失败：{}", jwksUri, ex.getMessage());
                    return Mono.empty();
                })
                .then()
                .doFinally(sig -> {
                    lastJwksRefreshMs.set(System.currentTimeMillis());
                    inFlightRefresh.set(null);
                })
                .cache();
        if (inFlightRefresh.compareAndSet(null, created)) {
            return created;
        }
        Mono<Void> winner = inFlightRefresh.get();
        return winner != null ? winner : created;
    }

    /**
     * 解析 JWKS JSON 响应并写入本地公钥缓存。
     *
     * @param body JWKS JSON 文本
     */
    private void parseAndCacheJwks(String body) {
        try {
            JWKSet jwkSet = JWKSet.parse(body);
            for (JWK jwk : jwkSet.getKeys()) {
                if (jwk instanceof RSAKey rsaKey && rsaKey.getKeyID() != null) {
                    publicKeyCache.put(rsaKey.getKeyID(), rsaKey.toRSAPublicKey());
                }
            }
            log.info("已从 {} 刷新 OAuth2 JWKS 公钥集，当前缓存公钥数={}", jwksUri, publicKeyCache.size());
        } catch (Exception ex) {
            log.warn("解析来自 {} 的 JWKS 载荷失败：{}", jwksUri, ex.getMessage());
        }
    }

    /**
     * 将 Nimbus {@link JWTClaimsSet} 映射为平台统一 {@link JwtTokenUtil.JwtClaims}。
     *
     * @param claimsSet Nimbus JWT 声明集
     * @return 平台统一声明对象
     */
    private JwtTokenUtil.JwtClaims mapClaims(JWTClaimsSet claimsSet) {
        String sub = safeString(claimsSet.getSubject());
        String username = safeString(claimsSet.getClaim("username"));
        String nickname = safeString(claimsSet.getClaim("nickname"));
        String tenantId = safeString(claimsSet.getClaim("tenantId"));
        if (tenantId.isEmpty()) {
            tenantId = TenantConstants.DEFAULT_TENANT;
        }
        List<String> roles = splitCsv(safeString(claimsSet.getClaim("roles")));
        List<String> perms = splitCsv(safeString(claimsSet.getClaim("perms")));
        boolean admin = Boolean.TRUE.equals(claimsSet.getClaim("admin"))
                || "true".equalsIgnoreCase(safeString(claimsSet.getClaim("admin")));
        String orgId = safeString(claimsSet.getClaim("orgId"));
        String orgCode = safeString(claimsSet.getClaim("orgCode"));
        String dataScope = safeString(claimsSet.getClaim("dataScope"));
        if (dataScope.isEmpty()) {
            dataScope = admin ? DataScopeType.ALL.name() : DataScopeType.SELF.name();
        }
        List<String> allowedOrgIds = splitCsv(safeString(claimsSet.getClaim("allowedOrgIds")));
        String allowedOrgRef = safeString(claimsSet.getClaim("allowedOrgRef"));
        long iat = claimsSet.getIssueTime() != null ? claimsSet.getIssueTime().toInstant().getEpochSecond() : 0L;
        long exp = claimsSet.getExpirationTime() != null ? claimsSet.getExpirationTime().toInstant().getEpochSecond() : 0L;
        return new JwtTokenUtil.JwtClaims(
                sub,
                username.isEmpty() ? sub : username,
                nickname.isEmpty() ? username : nickname,
                tenantId,
                roles,
                perms,
                admin,
                iat,
                exp,
                orgId,
                orgCode,
                dataScope,
                allowedOrgIds,
                allowedOrgRef
        );
    }

    /**
     * 安全转换对象为去首尾空格字符串。
     *
     * @param obj 任意声明值
     * @return 非空字符串
     */
    private String safeString(Object obj) {
        return obj == null ? "" : obj.toString().trim();
    }

    /**
     * 拆分逗号分隔声明值。
     *
     * @param csv 逗号分隔串
     * @return 非空元素列表
     */
    private List<String> splitCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
