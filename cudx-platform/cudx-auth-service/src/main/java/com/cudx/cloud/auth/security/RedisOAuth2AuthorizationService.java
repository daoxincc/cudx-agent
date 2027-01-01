package com.cudx.cloud.auth.security;

import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Redis 的标准 {@link RotatingAuthorizationService} 实现（内置有界本地内存降级兜底）。
 * <p>
 * 将授权码、Access Token、Refresh Token 与 OIDC ID Token 统一持久化至 Redis（自动 TTL 过期），
 * 并在保存/移除/撤销时实时同步 {@link OAuth2SessionService} 的 {@code jti} 活跃会话状态，供网关毫秒级校验；
 * 当 Redis 发生短暂故障或断连时，自动平滑降级至有界本地内存缓存，保障单实例/短时故障期间登录、刷新与撤销链路不中断。
 */
@Slf4j
@Service
public class RedisOAuth2AuthorizationService implements RotatingAuthorizationService {

    /** 仅当索引仍指向原授权时删除，避免并发续签重复成功。 */
    private static final RedisScript<Long> CONSUME_REFRESH = RedisScript.of("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    private static final String KEY_AUTH_PREFIX = "cudx:oauth2:auth:";
    private static final String KEY_STATE_PREFIX = "cudx:oauth2:state:";
    private static final String KEY_CODE_PREFIX = "cudx:oauth2:code:";
    private static final String KEY_ACCESS_PREFIX = "cudx:oauth2:access:";
    private static final String KEY_REFRESH_PREFIX = "cudx:oauth2:refresh:";
    private static final String KEY_ID_TOKEN_PREFIX = "cudx:oauth2:id_token:";
    private static final int MAX_LOCAL_ENTRIES = 10_000;

    private final StringRedisTemplate redisTemplate;
    private final OAuth2SessionService sessionService;
    private final long defaultTtlSeconds;

    /** Redis 不可用时的有界本地降级存储（authId -> 带过期时间的授权对象）。 */
    private final Map<String, LocalAuthEntry> localAuthById = new ConcurrentHashMap<>();
    /** Redis 不可用时的令牌索引降级存储（tokenIndexKey -> authId）。 */
    private final Map<String, LocalIndexEntry> localTokenIndex = new ConcurrentHashMap<>();

    private record LocalAuthEntry(OAuth2Authorization authorization, Instant expiresAt) {}

    private record LocalIndexEntry(String authId, Instant expiresAt) {}

    /**
     * 构造方法，注入 Redis 模板、会话管理服务与默认过期时长。
     *
     * @param redisTemplate     字符串 Redis 模板
     * @param sessionService    活跃会话管理服务
     * @param defaultTtlSeconds 授权记录默认留存时长（秒）
     */
    public RedisOAuth2AuthorizationService(
            StringRedisTemplate redisTemplate,
            OAuth2SessionService sessionService,
            @Value("${cudx.oauth2.authorization-ttl-seconds:43200}") long defaultTtlSeconds
    ) {
        this.redisTemplate = redisTemplate;
        this.sessionService = sessionService;
        this.defaultTtlSeconds = defaultTtlSeconds;
    }

    /**
     * 持久化 OAuth2 授权对象至 Redis 并建立各令牌索引，同时同步 {@code jti} 活跃会话状态；
     * Redis 异常时自动降级写入有界本地内存存储。
     *
     * @param authorization OAuth2 授权对象
     */
    @Override
    public void save(OAuth2Authorization authorization) {
        if (authorization == null) {
            return;
        }
        Duration ttl = resolveAuthorizationTtl(authorization);
        String authId = authorization.getId();
        LocalAuthEntry previousLocal = localAuthById.get(authId);
        boolean redisFailed = false;
        try {
            redisTemplate.opsForValue().set(KEY_AUTH_PREFIX + authId, serialize(authorization), ttl);

            String state = authorization.getAttribute(OAuth2ParameterNames.STATE);
            if (state != null && !state.isBlank()) {
                redisTemplate.opsForValue().set(KEY_STATE_PREFIX + sha256(state), authId, Duration.ofMinutes(10));
            }

            OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
            if (code != null) {
                redisTemplate.opsForValue().set(KEY_CODE_PREFIX + sha256(code.getToken().getTokenValue()), authId, Duration.ofMinutes(10));
            }

            OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
            if (accessToken != null) {
                Duration accessTtl = resolveTokenTtl(accessToken.getToken().getExpiresAt(), ttl);
                redisTemplate.opsForValue().set(KEY_ACCESS_PREFIX + sha256(accessToken.getToken().getTokenValue()), authId, accessTtl);
            }

            OAuth2Authorization.Token<OAuth2RefreshToken> refreshToken = authorization.getRefreshToken();
            if (refreshToken != null) {
                Duration refreshTtl = resolveTokenTtl(refreshToken.getToken().getExpiresAt(), ttl);
                redisTemplate.opsForValue().set(KEY_REFRESH_PREFIX + sha256(refreshToken.getToken().getTokenValue()), authId, refreshTtl);
            }

            OAuth2Authorization.Token<OidcIdToken> idToken = authorization.getToken(OidcIdToken.class);
            if (idToken != null) {
                Duration idTtl = resolveTokenTtl(idToken.getToken().getExpiresAt(), ttl);
                redisTemplate.opsForValue().set(KEY_ID_TOKEN_PREFIX + sha256(idToken.getToken().getTokenValue()), authId, idTtl);
            }
        } catch (Exception ex) {
            redisFailed = true;
            log.warn("保存 OAuth2 授权记录至 Redis 失败，已降级写入本地缓存: authId={}, reason={}", authId, ex.getMessage());
        }

        if (redisFailed) {
            saveToLocalFallback(authorization, ttl);
        } else if (previousLocal != null) {
            // 仅淘汰本次写入前的旧快照，防止下次故障时回退，也不覆盖并发写入的新快照。
            localAuthById.remove(authId, previousLocal);
        }
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
        if (accessToken != null) {
            syncAccessTokenSession(accessToken, authorization.getPrincipalName());
        }
    }

    /**
     * 从 Redis 与本地降级存储移除指定 OAuth2 授权记录与全部索引，并立即撤销关联的 {@code jti} 活跃会话。
     *
     * @param authorization OAuth2 授权对象
     */
    @Override
    public void remove(OAuth2Authorization authorization) {
        if (authorization == null) {
            return;
        }
        removeFromLocalFallback(authorization);
        try {
            redisTemplate.delete(KEY_AUTH_PREFIX + authorization.getId());
            String state = authorization.getAttribute(OAuth2ParameterNames.STATE);
            if (state != null && !state.isBlank()) {
                redisTemplate.delete(KEY_STATE_PREFIX + sha256(state));
            }
            OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
            if (code != null) {
                redisTemplate.delete(KEY_CODE_PREFIX + sha256(code.getToken().getTokenValue()));
            }
            OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
            if (accessToken != null) {
                redisTemplate.delete(KEY_ACCESS_PREFIX + sha256(accessToken.getToken().getTokenValue()));
            }
            OAuth2Authorization.Token<OAuth2RefreshToken> refreshToken = authorization.getRefreshToken();
            if (refreshToken != null) {
                redisTemplate.delete(KEY_REFRESH_PREFIX + sha256(refreshToken.getToken().getTokenValue()));
            }
            OAuth2Authorization.Token<OidcIdToken> idToken = authorization.getToken(OidcIdToken.class);
            if (idToken != null) {
                redisTemplate.delete(KEY_ID_TOKEN_PREFIX + sha256(idToken.getToken().getTokenValue()));
            }
        } catch (Exception ex) {
            log.warn("从 Redis 移除 OAuth2 授权记录失败（已清理本地兜底存储）: authId={}, reason={}",
                    authorization.getId(), ex.getMessage());
        }
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
        if (accessToken != null) {
            revokeAccessTokenSession(accessToken);
        }
    }

    /**
     * 按授权 ID 从 Redis 查询授权对象；Redis 异常或未命中时回查本地降级存储。
     *
     * @param id 授权 ID
     * @return OAuth2 授权对象或 {@code null}
     */
    @Override
    public OAuth2Authorization findById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            String payload = redisTemplate.opsForValue().get(KEY_AUTH_PREFIX + id);
            if (payload != null) {
                return deserialize(payload);
            }
        } catch (Exception ex) {
            log.warn("按 ID 从 Redis 查询 OAuth2 授权记录失败，回查本地缓存: authId={}, reason={}", id, ex.getMessage());
        }
        return findLocalById(id);
    }

    /**
     * 按令牌值与类型从 Redis 索引反查授权对象；Redis 异常或未命中时回查本地降级索引。
     *
     * @param token     令牌原文
     * @param tokenType 令牌类型（可为空，为空时依次检索所有索引）
     * @return OAuth2 授权对象或 {@code null}
     */
    @Override
    public OAuth2Authorization findByToken(String token, OAuth2TokenType tokenType) {
        if (token == null || token.isBlank()) {
            return null;
        }
        if (tokenType != null && resolveIndexPrefix(tokenType) == null) {
            return null;
        }
        String hash = sha256(token);
        String authId = null;
        try {
            authId = lookupRedisTokenIndex(hash, tokenType);
        } catch (Exception ex) {
            log.warn("按令牌从 Redis 查询 OAuth2 授权索引失败，回查本地缓存: reason={}", ex.getMessage());
        }
        if (authId == null) {
            authId = lookupLocalTokenIndex(hash, tokenType);
        }
        OAuth2Authorization current = authId != null ? findById(authId) : null;
        // 更新同一授权时旧索引可能尚未过期，按授权当前内容复核查询结果。
        return current != null && matchesToken(current, token, tokenType) ? current : null;
    }

    /**
     * 校验令牌或授权状态值是否仍属于当前授权，令牌有效期由调用方按协议判断。
     *
     * @param authorization 当前授权
     * @param value 查询值
     * @param type 指定类型，空值表示任意支持的类型
     * @return 查询值与当前授权匹配时返回真
     */
    private boolean matchesToken(OAuth2Authorization authorization, String value, OAuth2TokenType type) {
        if (type == null || OAuth2ParameterNames.STATE.equals(type.getValue())) {
            if (value.equals(authorization.getAttribute(OAuth2ParameterNames.STATE))) {
                return true;
            }
            return type == null && authorization.getToken(value) != null;
        }
        OAuth2Authorization.Token<?> current = switch (type.getValue()) {
            case OAuth2ParameterNames.ACCESS_TOKEN -> authorization.getAccessToken();
            case OAuth2ParameterNames.REFRESH_TOKEN -> authorization.getRefreshToken();
            case OAuth2ParameterNames.CODE -> authorization.getToken(OAuth2AuthorizationCode.class);
            case OidcParameterNames.ID_TOKEN -> authorization.getToken(OidcIdToken.class);
            default -> null;
        };
        return current != null && value.equals(current.getToken().getTokenValue());
    }

    /**
     * 按令牌类型查询 Redis 索引键。
     *
     * @param hash      令牌 SHA-256 摘要
     * @param tokenType 令牌类型（可为空）
     * @return 命中的授权 ID，未命中返回 {@code null}
     */
    private String lookupRedisTokenIndex(String hash, OAuth2TokenType tokenType) {
        if (tokenType == null) {
            return firstNonNull(
                    redisTemplate.opsForValue().get(KEY_ACCESS_PREFIX + hash),
                    redisTemplate.opsForValue().get(KEY_REFRESH_PREFIX + hash),
                    redisTemplate.opsForValue().get(KEY_CODE_PREFIX + hash),
                    redisTemplate.opsForValue().get(KEY_STATE_PREFIX + hash),
                    redisTemplate.opsForValue().get(KEY_ID_TOKEN_PREFIX + hash)
            );
        }
        return redisTemplate.opsForValue().get(resolveIndexPrefix(tokenType) + hash);
    }

    /**
     * 按令牌类型查询本地降级索引表。
     *
     * @param hash      令牌 SHA-256 摘要
     * @param tokenType 令牌类型（可为空）
     * @return 命中的授权 ID，未命中返回 {@code null}
     */
    private String lookupLocalTokenIndex(String hash, OAuth2TokenType tokenType) {
        if (tokenType == null) {
            return firstNonNull(
                    getValidLocalIndex(KEY_ACCESS_PREFIX + hash),
                    getValidLocalIndex(KEY_REFRESH_PREFIX + hash),
                    getValidLocalIndex(KEY_CODE_PREFIX + hash),
                    getValidLocalIndex(KEY_STATE_PREFIX + hash),
                    getValidLocalIndex(KEY_ID_TOKEN_PREFIX + hash)
            );
        }
        return getValidLocalIndex(resolveIndexPrefix(tokenType) + hash);
    }

    /**
     * 根据令牌类型解析对应的索引前缀。
     *
     * @param tokenType OAuth2 令牌类型
     * @return 对应的索引键前缀，类型不支持时返回空值
     */
    private String resolveIndexPrefix(OAuth2TokenType tokenType) {
        if (OAuth2ParameterNames.STATE.equals(tokenType.getValue())) {
            return KEY_STATE_PREFIX;
        }
        if (OAuth2ParameterNames.CODE.equals(tokenType.getValue())) {
            return KEY_CODE_PREFIX;
        }
        if (OAuth2TokenType.ACCESS_TOKEN.equals(tokenType)) {
            return KEY_ACCESS_PREFIX;
        }
        if (OAuth2TokenType.REFRESH_TOKEN.equals(tokenType)) {
            return KEY_REFRESH_PREFIX;
        }
        return OidcParameterNames.ID_TOKEN.equals(tokenType.getValue()) ? KEY_ID_TOKEN_PREFIX : null;
    }

    /**
     * 将授权记录及其令牌索引写入有界本地降级存储。
     *
     * @param authorization OAuth2 授权对象
     * @param ttl           授权记录有效时长
     */
    private void saveToLocalFallback(OAuth2Authorization authorization, Duration ttl) {
        Instant now = Instant.now();
        evictExpiredLocalIfNeeded(now);
        String authId = authorization.getId();
        localAuthById.put(authId, new LocalAuthEntry(authorization, now.plus(ttl)));

        String state = authorization.getAttribute(OAuth2ParameterNames.STATE);
        if (state != null && !state.isBlank()) {
            localTokenIndex.put(KEY_STATE_PREFIX + sha256(state), new LocalIndexEntry(authId, now.plus(Duration.ofMinutes(10))));
        }
        OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
        if (code != null) {
            localTokenIndex.put(KEY_CODE_PREFIX + sha256(code.getToken().getTokenValue()),
                    new LocalIndexEntry(authId, now.plus(Duration.ofMinutes(10))));
        }
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
        if (accessToken != null) {
            Duration accessTtl = resolveTokenTtl(accessToken.getToken().getExpiresAt(), ttl);
            localTokenIndex.put(KEY_ACCESS_PREFIX + sha256(accessToken.getToken().getTokenValue()),
                    new LocalIndexEntry(authId, now.plus(accessTtl)));
        }
        OAuth2Authorization.Token<OAuth2RefreshToken> refreshToken = authorization.getRefreshToken();
        if (refreshToken != null) {
            Duration refreshTtl = resolveTokenTtl(refreshToken.getToken().getExpiresAt(), ttl);
            localTokenIndex.put(KEY_REFRESH_PREFIX + sha256(refreshToken.getToken().getTokenValue()),
                    new LocalIndexEntry(authId, now.plus(refreshTtl)));
        }
        OAuth2Authorization.Token<OidcIdToken> idToken = authorization.getToken(OidcIdToken.class);
        if (idToken != null) {
            Duration idTtl = resolveTokenTtl(idToken.getToken().getExpiresAt(), ttl);
            localTokenIndex.put(KEY_ID_TOKEN_PREFIX + sha256(idToken.getToken().getTokenValue()),
                    new LocalIndexEntry(authId, now.plus(idTtl)));
        }
    }

    /**
     * 从本地降级存储移除指定授权记录及其索引。
     *
     * @param authorization 待移除的 OAuth2 授权对象
     */
    private void removeFromLocalFallback(OAuth2Authorization authorization) {
        localAuthById.remove(authorization.getId());
        String state = authorization.getAttribute(OAuth2ParameterNames.STATE);
        if (state != null && !state.isBlank()) {
            localTokenIndex.remove(KEY_STATE_PREFIX + sha256(state));
        }
        OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
        if (code != null) {
            localTokenIndex.remove(KEY_CODE_PREFIX + sha256(code.getToken().getTokenValue()));
        }
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
        if (accessToken != null) {
            localTokenIndex.remove(KEY_ACCESS_PREFIX + sha256(accessToken.getToken().getTokenValue()));
        }
        OAuth2Authorization.Token<OAuth2RefreshToken> refreshToken = authorization.getRefreshToken();
        if (refreshToken != null) {
            localTokenIndex.remove(KEY_REFRESH_PREFIX + sha256(refreshToken.getToken().getTokenValue()));
        }
        OAuth2Authorization.Token<OidcIdToken> idToken = authorization.getToken(OidcIdToken.class);
        if (idToken != null) {
            localTokenIndex.remove(KEY_ID_TOKEN_PREFIX + sha256(idToken.getToken().getTokenValue()));
        }
    }

    /**
     * 从本地降级存储按授权 ID 查询未过期的授权对象，过期条目顺带惰性清理。
     *
     * @param id 授权 ID
     * @return 有效的 OAuth2 授权对象或 {@code null}
     */
    private OAuth2Authorization findLocalById(String id) {
        LocalAuthEntry entry = localAuthById.get(id);
        if (entry == null) {
            return null;
        }
        if (entry.expiresAt().isBefore(Instant.now())) {
            localAuthById.remove(id, entry);
            return null;
        }
        return entry.authorization();
    }

    /**
     * 从本地降级索引表查询未过期的授权 ID，过期条目顺带惰性清理。
     *
     * @param key 令牌索引键
     * @return 关联的授权 ID 或 {@code null}
     */
    private String getValidLocalIndex(String key) {
        LocalIndexEntry entry = localTokenIndex.get(key);
        if (entry == null) {
            return null;
        }
        // 共享存储恢复后，已淘汰快照的索引随访问清理。
        if (!localAuthById.containsKey(entry.authId()) || entry.expiresAt().isBefore(Instant.now())) {
            localTokenIndex.remove(key, entry);
            return null;
        }
        return entry.authId();
    }

    /**
     * 当本地降级存储达到容量上限时淘汰已过期条目；若仍超限则清空以防内存泄漏。
     *
     * @param now 当前时间戳
     */
    private void evictExpiredLocalIfNeeded(Instant now) {
        if (localAuthById.size() >= MAX_LOCAL_ENTRIES) {
            localAuthById.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
            if (localAuthById.size() >= MAX_LOCAL_ENTRIES) {
                localAuthById.clear();
            }
        }
        if (localTokenIndex.size() >= MAX_LOCAL_ENTRIES * 4) {
            localTokenIndex.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now)
                    || !localAuthById.containsKey(e.getValue().authId()));
            if (localTokenIndex.size() >= MAX_LOCAL_ENTRIES * 4) {
                localTokenIndex.clear();
            }
        }
    }

    /**
     * 将访问令牌对应的 {@code jti} 同步至活跃会话（被撤销时立即删除）。
     *
     * @param accessToken   访问令牌包装对象
     * @param principalName 默认主体标识
     */
    private void syncAccessTokenSession(OAuth2Authorization.Token<OAuth2AccessToken> accessToken, String principalName) {
        Map<String, Object> claims = accessToken.getClaims();
        if (claims == null) {
            return;
        }
        Object jtiObj = claims.get("jti");
        if (jtiObj == null) {
            return;
        }
        String jti = jtiObj.toString();
        String owner = claims.get("sub") != null ? claims.get("sub").toString() : principalName;
        if (accessToken.isInvalidated()) {
            sessionService.revokeSession(jti, owner);
        } else {
            sessionService.registerSession(jti, owner, accessToken.getToken().getExpiresAt());
        }
    }

    /**
     * 从访问令牌声明中提取 {@code jti} 并撤销活跃会话。
     *
     * @param accessToken 访问令牌包装对象
     */
    private void revokeAccessTokenSession(OAuth2Authorization.Token<OAuth2AccessToken> accessToken) {
        Map<String, Object> claims = accessToken.getClaims();
        if (claims != null && claims.get("jti") != null) {
            String owner = claims.get("sub") != null ? claims.get("sub").toString() : null;
            sessionService.revokeSession(claims.get("jti").toString(), owner);
        }
    }

    /**
     * 计算整条授权记录的最大有效留存时长。
     *
     * @param authorization OAuth2 授权对象
     * @return Redis TTL 时长
     */
    private Duration resolveAuthorizationTtl(OAuth2Authorization authorization) {
        Instant maxExpires = null;
        if (authorization.getRefreshToken() != null && authorization.getRefreshToken().getToken().getExpiresAt() != null) {
            maxExpires = authorization.getRefreshToken().getToken().getExpiresAt();
        }
        if (authorization.getAccessToken() != null && authorization.getAccessToken().getToken().getExpiresAt() != null) {
            Instant accessExp = authorization.getAccessToken().getToken().getExpiresAt();
            if (maxExpires == null || accessExp.isAfter(maxExpires)) {
                maxExpires = accessExp;
            }
        }
        return resolveTokenTtl(maxExpires, Duration.ofSeconds(defaultTtlSeconds));
    }

    /**
     * 根据过期时间戳计算剩余 TTL，不足 60 秒时兜底保留 60 秒。
     *
     * @param expiresAt 过期时间
     * @param fallback  兜底时长
     * @return Redis TTL 时长
     */
    private Duration resolveTokenTtl(Instant expiresAt, Duration fallback) {
        if (expiresAt == null) {
            return fallback;
        }
        long seconds = Duration.between(Instant.now(), expiresAt).getSeconds();
        return Duration.ofSeconds(Math.max(60L, seconds));
    }

    /**
     * 计算令牌的 SHA-256 摘要作为 Redis 索引键后缀。
     *
     * @param raw 令牌原文
     * @return 十六进制 SHA-256 摘要
     */
    private String sha256(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    /**
     * 返回首个非空字符串。
     *
     * @param candidates 候选字符串数组
     * @return 首个非空值或 {@code null}
     */
    private String firstNonNull(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c;
            }
        }
        return null;
    }

    /**
     * 将 {@link OAuth2Authorization} 序列化为 Base64 字符串。
     *
     * @param authorization 授权对象
     * @return Base64 序列化串
     */
    private String serialize(OAuth2Authorization authorization) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(authorization);
            return Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize OAuth2Authorization for Redis", ex);
        }
    }

    /**
     * 将 Base64 字符串反序列化为 {@link OAuth2Authorization}。
     *
     * @param encoded Base64 序列化串
     * @return OAuth2 授权对象，反序列化异常时返回 {@code null}
     */
    private OAuth2Authorization deserialize(String encoded) {
        try (ByteArrayInputStream bais = new ByteArrayInputStream(Base64.getDecoder().decode(encoded));
             ObjectInputStream ois = new ObjectInputStream(bais)) {
            return (OAuth2Authorization) ois.readObject();
        } catch (Exception ex) {
            log.warn("从 Redis 反序列化 OAuth2 授权记录失败: reason={}", ex.getMessage());
            return null;
        }
    }

    /** {@inheritDoc} */
    @Override
    public boolean consumeRefreshToken(OAuth2Authorization existing, OAuth2Authorization renewed) {
        // 降级保存的新授权无法跨实例读取，不能用它替换原会话。
        if (localAuthById.containsKey(renewed.getId())) {
            // 刷新令牌签发失败
            throw BusinessException.of(AuthErrorCode.REFRESH_TOKEN_ISSUE_FAILED);
        }
        var refresh = existing.getRefreshToken();
        if (refresh == null || !refresh.isActive()) {
            return false;
        }
        String key = KEY_REFRESH_PREFIX + sha256(refresh.getToken().getTokenValue());
        try {
            Long consumed = redisTemplate.execute(CONSUME_REFRESH, List.of(key), existing.getId());
            return Long.valueOf(1L).equals(consumed);
        } catch (DataAccessException | IllegalStateException ex) {
            log.warn("无法确认刷新令牌消费结果，拒绝续签，授权编号={}", existing.getId(), ex);
            // 刷新令牌签发失败
            throw BusinessException.of(AuthErrorCode.REFRESH_TOKEN_ISSUE_FAILED);
        }
    }
}
