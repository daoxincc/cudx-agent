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

    private static final int SUCCESS_CODE = R.ok().code();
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
                    log.warn("向 Redis 写入大组织权限集合失败（key={}）：{}", key, ex.getMessage());
                    return Mono.just(false);
                })
                .thenReturn(updated);
    }

    /**
     * 比对 Redis 批量查询得到的租户/用户版本号与缓存快照版本，命中则直接应用，否则触发单飞回源刷新。
     *
     * @param claims   JWT 验签得到的初始声明
     * @param tenantId 规范化租户标识
     * @param values   Redis multiGet 返回值列表（依次为租户版本、用户版本、快照 JSON）
     * @return 最新生效的权限声明
     */
    private Mono<JwtTokenUtil.JwtClaims> handleRedisLookup(
            JwtTokenUtil.JwtClaims claims,
            String tenantId,
            List<String> values
    ) {
        String tenantVer = (values != null && !values.isEmpty()) ? values.get(0) : null;
        String userVer = (values != null && values.size() > 1) ? values.get(1) : null;
        String snapshotJson = (values != null && values.size() > 2) ? values.get(2) : null;
        String expectedVersion = AuthScopeCacheConstants.composeVersion(tenantVer, userVer);

        // 版本号一致时直接复用缓存快照，实现零回源放行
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

    /**
     * 通过内部接口向系统服务单飞拉取最新动态权限快照，合并同租户/用户/组织/版本的并发回源请求。
     *
     * @param claims          JWT 初始声明
     * @param tenantId        规范化租户标识
     * @param expectedVersion 期望组合版本号
     * @return 包装在 {@link Optional} 中的最新权限快照
     */
    private Mono<Optional<AuthScopeSnapshot>> refreshFromSystemService(
            JwtTokenUtil.JwtClaims claims,
            String tenantId,
            String expectedVersion
    ) {
        String orgId = claims.activeOrgId() != null ? claims.activeOrgId().trim() : "";
        String flightKey = tenantId + ":" + claims.userId() + ":" + orgId + ":" + expectedVersion;
        // 命中同 key 在途请求直接复用，防止缓存击穿导致回源风暴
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
                .exchangeToMono(response -> {
                    // 仅服务端不可用和传输故障进入降级策略，显式拒绝不能回退到旧声明。
                    if (response.statusCode().is5xxServerError()) {
                        return response.<R<AuthScopeSnapshot>>createError();
                    }
                    if (!response.statusCode().is2xxSuccessful()) {
                        return Mono.empty();
                    }
                    return response.bodyToMono(SNAPSHOT_RESPONSE_TYPE);
                })
                .timeout(refreshTimeout)
                .filter(resp -> resp.code() == SUCCESS_CODE)
                .map(resp -> Optional.ofNullable(resp.data()))
                .onErrorResume(ex -> {
                    log.warn("从 {} 刷新动态权限快照失败：{}", targetUri, ex.getMessage());
                    return Mono.just(Optional.empty());
                })
                // 在共享回源结果前复核版本，避免响应传输期间的撤销被旧快照覆盖。
                .filterWhen(result -> {
                    if (result.isEmpty()) {
                        // 降级前确认回源期间权限未变，防止其他节点已撤销权限后仍沿用旧声明。
                        return failOpen ? isCurrentVersion(tenantId, claims.userId(), expectedVersion) : Mono.just(true);
                    }
                    AuthScopeSnapshot snapshot = result.get();
                    return snapshot.active()
                            ? isCurrentVersion(tenantId, claims.userId(), snapshot.version())
                            : Mono.just(true);
                })
                // 在 cache 通知订阅者前移除已结束的请求，避免同步重试复用刚失败的结果。
                .doOnTerminate(() -> inFlightRefreshes.remove(flightKey))
                .cache();

        Mono<Optional<AuthScopeSnapshot>> winner = inFlightRefreshes.putIfAbsent(flightKey, created);
        return winner != null ? winner : created;
    }

    /**
     * 将权威权限快照合并到 JWT 声明中；若账号或任职已被禁用则拒绝放行。
     *
     * @param original 原始 JWT 声明
     * @param snapshot 最新动态权限快照
     * @return 合并后的声明；禁用态返回空 {@link Mono}
     */
    private Mono<JwtTokenUtil.JwtClaims> applySnapshot(
            JwtTokenUtil.JwtClaims original,
            AuthScopeSnapshot snapshot
    ) {
        if (!snapshot.active()) {
            log.info("动态权限快照已失效或账号已禁用，拒绝令牌放行：userId={}，orgId={}，version={}",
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

    /**
     * 动态权限解析失败或超时时的降级处理（按 {@code failOpen} 决定回退 JWT 声明或 Fail-Closed 拒绝令牌）。
     *
     * @param claims 原始 JWT 声明
     * @param reason 降级触发原因
     * @param ex     触发异常（可为 {@code null}）
     * @return 降级后的声明或空 {@link Mono}
     */
    private Mono<JwtTokenUtil.JwtClaims> handleFallback(
            JwtTokenUtil.JwtClaims claims,
            String reason,
            Throwable ex
    ) {
        String detail = ex != null ? ex.getMessage() : "unavailable";
        if (failOpen) {
            log.warn("动态权限解析降级（fail-open，回退使用 JWT 声明）：reason={}，userId={}，detail={}", reason, claims.userId(), detail);
            return ensureLargeOrgRef(claims);
        }
        log.warn("动态权限解析降级（fail-closed，拒绝令牌）：reason={}，userId={}，detail={}", reason, claims.userId(), detail);
        return Mono.empty();
    }

    /**
     * 判断当前声明是否应跳过动态权限解析（机密服务客户端或非 UUID 用户标识直接透传）。
     *
     * @param claims JWT 声明
     * @return 应跳过动态解析返回 {@code true}
     */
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

    /**
     * 将 Redis 中缓存的 JSON 反序列化为 {@link AuthScopeSnapshot}，解析失败时返回 {@code null} 触发回源。
     *
     * @param rawJson 缓存 JSON 字符串
     * @return 权限快照对象或 {@code null}
     */
    private AuthScopeSnapshot parseSnapshot(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(rawJson, AuthScopeSnapshot.class);
        } catch (Exception ex) {
            log.warn("反序列化缓存的 AuthScopeSnapshot JSON 失败：{}", ex.getMessage());
            return null;
        }
    }

    /**
     * 将超时时间钳位到允许的安全区间内，避免异常配置导致过短超时或长期阻塞。
     *
     * @param rawMs 原始超时毫秒数
     * @return 合法区间内的超时毫秒数
     */
    private long clampTimeout(long rawMs) {
        return Math.max(MIN_TIMEOUT_MS, Math.min(rawMs, MAX_TIMEOUT_MS));
    }

    /**
     * 核对待使用的权限版本与当前租户、用户组合版本。明确过期或无法复核时拒绝本次请求。
     *
     * @param tenantId 规范化租户编号
     * @param userId 用户编号
     * @param version 回源快照版本或降级前的初始版本
     * @return 是否可应用该快照
     */
    private Mono<Boolean> isCurrentVersion(String tenantId, String userId, String version) {
        return redisTemplate.opsForValue()
                .multiGet(List.of(AuthScopeCacheConstants.tenantVersionKey(tenantId),
                        AuthScopeCacheConstants.userVersionKey(tenantId, userId)))
                .timeout(redisTimeout)
                .map(values -> values.size() == 2
                        && AuthScopeCacheConstants.composeVersion(values.get(0), values.get(1)).equals(version))
                .onErrorResume(ex -> {
                    log.warn("复核动态权限快照版本失败，拒绝本次请求，用户编号={}", userId, ex);
                    return Mono.just(false);
                });
    }
}
