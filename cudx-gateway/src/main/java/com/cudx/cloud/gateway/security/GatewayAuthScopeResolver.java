package com.cudx.cloud.gateway.security;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.AuthScopeSnapshot;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.JwtTokenUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.loadbalancer.reactive.ReactorLoadBalancerExchangeFilterFunction;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网关动态权威权限同步与大组织集合防 431 裁剪解析器。
 * <ol>
 *   <li>单次 Redis {@code MGET} 并发读取租户结构版本、单用户版本与权限快照；版本一致时零 RPC 直接返回最新权威权限；</li>
 *   <li>版本变化或缓存未命中时，通过 Single-Flight 单飞机制异步回源 {@code cudx-system-service} 刷新快照；</li>
 *   <li>当快照指示账号已禁用/删除或当前激活组织任职已被撤除（{@code active=false}）时，返回空信号触发网关立即返回 401；</li>
 *   <li>当允许访问组织数超过内联阈值时，自动外置为 {@code X-Allowed-Org-Ref} 短引用，根除 HTTP 431 溢出风险。</li>
 * </ol>
 */
@Slf4j
@Component
public class GatewayAuthScopeResolver {

    private static final long MIN_TIMEOUT_MS = 100L;
    private static final long MAX_TIMEOUT_MS = 10_000L;

    private static final ParameterizedTypeReference<R<AuthScopeSnapshot>> SNAPSHOT_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final WebClient webClient;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final String systemScopeUri;
    private final boolean dynamicScopeEnabled;
    private final Duration redisTimeout;
    private final Duration refreshTimeout;
    private final boolean failOpen;

    /** 按 (tenantId:userId:orgId:expectedVersion) 合并并发回源刷新，防止权限变更瞬间缓存击穿。 */
    private final Map<String, Mono<Optional<AuthScopeSnapshot>>> inFlightRefreshes = new ConcurrentHashMap<>();

    /**
     * 构造方法，注入负载均衡过滤器、响应式 Redis 模板、OAuth2 网关配置与 Jackson 3 序列化器。
     *
     * @param lbFunction    Spring Cloud 响应式负载均衡过滤器
     * @param redisTemplate 响应式 Redis 字符串模板
     * @param properties    OAuth2 JWT 与动态权限配置属性
     * @param objectMapper  Jackson 3 对象映射器
     */
    @Autowired
    public GatewayAuthScopeResolver(
            ReactorLoadBalancerExchangeFilterFunction lbFunction,
            ReactiveStringRedisTemplate redisTemplate,
            OAuth2JwtProperties properties,
            ObjectMapper objectMapper
    ) {
        OAuth2JwtProperties effective = properties != null ? properties : new OAuth2JwtProperties();
        this.webClient = lbFunction != null
                ? WebClient.builder().filter(lbFunction).build()
                : WebClient.builder().build();
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.systemScopeUri = effective.getSystemScopeUri();
        this.dynamicScopeEnabled = effective.isDynamicScopeEnabled();
        this.redisTimeout = Duration.ofMillis(clampTimeout(effective.getSessionRedisTimeoutMs()));
        this.refreshTimeout = Duration.ofMillis(clampTimeout(effective.getScopeRefreshTimeoutMs()));
        this.failOpen = effective.resolveScopeRefreshFailOpen();
    }

    /**
     * 同步并解析当前会话的最新权威权限声明。
     *
     * @param claims 已通过签名与活跃会话校验的 JWT 声明
     * @return 最新权威权限声明；若账号/激活组织已失效或严格模式下刷新失败则返回空 {@link Mono}
     */
    public Mono<JwtTokenUtil.JwtClaims> resolveLatestClaims(JwtTokenUtil.JwtClaims claims) {
        if (claims == null) {
            return Mono.empty();
        }
        if (!dynamicScopeEnabled || shouldBypassDynamicResolution(claims)) {
            return ensureLargeOrgRef(claims);
        }
        String tenantId = AuthScopeCacheConstants.normalizeTenant(claims.tenantId());
        String userId = claims.userId();
        String orgId = claims.activeOrgId();
        String tenantVerKey = AuthScopeCacheConstants.tenantVersionKey(tenantId);
        String userVerKey = AuthScopeCacheConstants.userVersionKey(tenantId, userId);
        String snapshotKey = AuthScopeCacheConstants.snapshotKey(tenantId, userId, orgId);

        return redisTemplate.opsForValue()
                .multiGet(List.of(tenantVerKey, userVerKey, snapshotKey))
                .timeout(redisTimeout)
                .flatMap(values -> handleRedisLookup(claims, tenantId, values))
                .onErrorResume(ex -> handleFallback(claims, "Redis dynamic scope lookup failed", ex));
    }

    /**
     * 确保超过内联阈值的组织集合已生成内容寻址引用并写入 Redis，防止下游透传触发 HTTP 431。
     *
     * @param claims 当前权限声明
     * @return 补齐外置引用 ID 后的权限声明
     */
    public Mono<JwtTokenUtil.JwtClaims> ensureLargeOrgRef(JwtTokenUtil.JwtClaims claims) {
        if (claims == null) {
            return Mono.empty();
        }
        List<String> allowedOrgs = claims.allowedOrgIds() != null ? claims.allowedOrgIds() : List.of();
        if (allowedOrgs.size() <= AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS) {
            return Mono.just(claims);
        }
        String existingRef = claims.allowedOrgRef();
        if (existingRef != null && !existingRef.isBlank()) {
            return Mono.just(claims);
        }
        List<String> normalized = allowedOrgs.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .toList();
        String refId = AuthScopeCacheConstants.computeOrgSetRef(normalized);
        String key = AuthScopeCacheConstants.orgSetKey(claims.tenantId(), refId);
        JwtTokenUtil.JwtClaims updated = new JwtTokenUtil.JwtClaims(
                claims.userId(),
                claims.username(),
                claims.nickname(),
                claims.tenantId(),
                claims.roles(),
                claims.permissions(),
                claims.isAdmin(),
                claims.issuedAtEpochSec(),
                claims.expiresAtEpochSec(),
                claims.activeOrgId(),
                claims.activeOrgCode(),
                claims.dataScope(),
                normalized,
                refId
        );
        if (redisTemplate == null) {
            return Mono.just(updated);
        }
        return redisTemplate.opsForValue()
                .set(key, String.join(",", normalized), AuthScopeCacheConstants.ORG_SET_TTL)
                .timeout(redisTimeout)
                .onErrorResume(ex -> {
                    log.warn("Failed to store large allowed org set in Redis (key={}): {}", key, ex.getMessage());
                    return Mono.just(false);
                })
                .thenReturn(updated);
    }

    private Mono<JwtTokenUtil.JwtClaims> handleRedisLookup(
            JwtTokenUtil.JwtClaims claims,
            String tenantId,
            List<String> values
    ) {
        String tenantVer = (values != null && !values.isEmpty()) ? values.get(0) : null;
        String userVer = (values != null && values.size() > 1) ? values.get(1) : null;
        String snapshotJson = (values != null && values.size() > 2) ? values.get(2) : null;
        String expectedVersion = AuthScopeCacheConstants.composeVersion(tenantVer, userVer);

        AuthScopeSnapshot cached = parseSnapshot(snapshotJson);
        if (cached != null && expectedVersion.equals(cached.version())) {
            return applySnapshot(claims, cached);
        }
        return refreshFromSystemService(claims, tenantId, expectedVersion)
                .flatMap(opt -> {
                    if (opt.isPresent()) {
                        return applySnapshot(claims, opt.get());
                    }
                    return handleFallback(claims, "System scope snapshot refresh returned empty", null);
                });
    }

    private Mono<Optional<AuthScopeSnapshot>> refreshFromSystemService(
            JwtTokenUtil.JwtClaims claims,
            String tenantId,
            String expectedVersion
    ) {
        String orgId = claims.activeOrgId() != null ? claims.activeOrgId().trim() : "";
        String flightKey = tenantId + ":" + claims.userId() + ":" + orgId + ":" + expectedVersion;
        Mono<Optional<AuthScopeSnapshot>> existing = inFlightRefreshes.get(flightKey);
        if (existing != null) {
            return existing;
        }
        UriComponentsBuilder uriBuilder = UriComponentsBuilder.fromUriString(systemScopeUri)
                .queryParam("tenantId", tenantId)
                .queryParam("userId", claims.userId());
        if (!orgId.isEmpty()) {
            uriBuilder.queryParam("orgId", orgId);
        }
        String targetUri = uriBuilder.build(true).toUriString();

        Mono<Optional<AuthScopeSnapshot>> created = webClient.get()
                .uri(targetUri)
                .retrieve()
                .bodyToMono(SNAPSHOT_RESPONSE_TYPE)
                .timeout(refreshTimeout)
                .map(resp -> Optional.ofNullable(resp != null ? resp.data() : null))
                .onErrorResume(ex -> {
                    log.warn("Failed to refresh dynamic auth scope from {}: {}", targetUri, ex.getMessage());
                    return Mono.just(Optional.empty());
                })
                .doFinally(sig -> inFlightRefreshes.remove(flightKey))
                .cache();

        Mono<Optional<AuthScopeSnapshot>> winner = inFlightRefreshes.putIfAbsent(flightKey, created);
        return winner != null ? winner : created;
    }

    private Mono<JwtTokenUtil.JwtClaims> applySnapshot(
            JwtTokenUtil.JwtClaims original,
            AuthScopeSnapshot snapshot
    ) {
        if (!snapshot.active()) {
            log.info("Rejected token due to revoked/disabled dynamic auth scope: userId={}, orgId={}, version={}",
                    original.userId(), original.activeOrgId(), snapshot.version());
            return Mono.empty();
        }
        List<String> roles = snapshot.roles() != null ? snapshot.roles() : List.of();
        List<String> perms = snapshot.permissions() != null ? snapshot.permissions() : List.of();
        List<String> allowedOrgs = snapshot.allowedOrgIds() != null ? snapshot.allowedOrgIds() : List.of();
        String dataScope = (snapshot.dataScope() != null && !snapshot.dataScope().isBlank())
                ? snapshot.dataScope()
                : (snapshot.admin() ? DataScopeType.ALL.name() : DataScopeType.SELF.name());
        String allowedOrgRef = snapshot.allowedOrgRef() != null ? snapshot.allowedOrgRef() : "";
        JwtTokenUtil.JwtClaims merged = new JwtTokenUtil.JwtClaims(
                original.userId(),
                original.username(),
                original.nickname(),
                original.tenantId(),
                roles,
                perms,
                snapshot.admin(),
                original.issuedAtEpochSec(),
                original.expiresAtEpochSec(),
                snapshot.activeOrgId() != null ? snapshot.activeOrgId() : "",
                snapshot.activeOrgCode() != null ? snapshot.activeOrgCode() : "",
                dataScope,
                allowedOrgs,
                allowedOrgRef
        );
        return ensureLargeOrgRef(merged);
    }

    private Mono<JwtTokenUtil.JwtClaims> handleFallback(
            JwtTokenUtil.JwtClaims claims,
            String reason,
            Throwable ex
    ) {
        String detail = ex != null ? ex.getMessage() : "unavailable";
        if (failOpen) {
            log.warn("{} for userId={} (fail-open, fallback to JWT claims): {}", reason, claims.userId(), detail);
            return ensureLargeOrgRef(claims);
        }
        log.warn("{} for userId={} (fail-closed, reject token): {}", reason, claims.userId(), detail);
        return Mono.empty();
    }

    private boolean shouldBypassDynamicResolution(JwtTokenUtil.JwtClaims claims) {
        if (claims.roles() != null && claims.roles().contains(BuiltInRoleConstants.ROLE_SERVICE_CLIENT)) {
            return true;
        }
        if (claims.userId() == null || claims.userId().isBlank()) {
            return true;
        }
        try {
            UUID.fromString(claims.userId().trim());
            return false;
        } catch (IllegalArgumentException ex) {
            return true;
        }
    }

    private AuthScopeSnapshot parseSnapshot(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(rawJson, AuthScopeSnapshot.class);
        } catch (Exception ex) {
            log.warn("Failed to deserialize cached AuthScopeSnapshot JSON: {}", ex.getMessage());
            return null;
        }
    }

    private long clampTimeout(long rawMs) {
        return Math.max(MIN_TIMEOUT_MS, Math.min(rawMs, MAX_TIMEOUT_MS));
    }
}
