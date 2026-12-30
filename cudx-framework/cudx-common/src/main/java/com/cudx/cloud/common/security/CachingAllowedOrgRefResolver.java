package com.cudx.cloud.common.security;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于不可变内容寻址的有界本地缓存包装解析器。
 * <p>
 * 由于 {@code refId} 为组织集合内容的 SHA-256 摘要，同一 {@code (tenantId, refId)} 对应的组织集合
 * 在生命周期内完全不可变，本地缓存不存在脏读风险，可实现纳秒级复用并大幅降低 Redis 与内部 HTTP 压力。
 */
public class CachingAllowedOrgRefResolver implements AllowedOrgRefResolver {

    private static final int DEFAULT_MAX_ENTRIES = 1024;
    private static final Duration DEFAULT_TTL = Duration.ofMinutes(5);

    private final AllowedOrgRefResolver delegate;
    private final int maxEntries;
    private final Duration ttl;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    private record CacheEntry(Set<String> orgIds, Instant expiresAt) {
    }

    /**
     * 使用默认容量（1024）与默认 TTL（5 分钟）构造缓存包装解析器。
     *
     * @param delegate 下层实际解析器
     */
    public CachingAllowedOrgRefResolver(AllowedOrgRefResolver delegate) {
        this(delegate, DEFAULT_MAX_ENTRIES, DEFAULT_TTL);
    }

    /**
     * 自定义容量与 TTL 构造缓存包装解析器。
     *
     * @param delegate   下层实际解析器
     * @param maxEntries 最大本地缓存条数
     * @param ttl        单条缓存有效时长
     */
    public CachingAllowedOrgRefResolver(AllowedOrgRefResolver delegate, int maxEntries, Duration ttl) {
        this.delegate = delegate;
        this.maxEntries = Math.max(16, maxEntries);
        this.ttl = (ttl != null && !ttl.isNegative() && !ttl.isZero()) ? ttl : DEFAULT_TTL;
    }

    /**
     * 优先从不可变本地缓存读取，未命中或已过期时回源下层解析器；仅缓存非空解析结果，防止瞬时故障污染缓存。
     *
     * @param tenantId 租户标识
     * @param refId    内容寻址引用 ID
     * @return 解析得到的不可变组织 UUID 字符串集合
     */
    @Override
    public Set<String> resolve(String tenantId, String refId) {
        if (refId == null || refId.isBlank() || delegate == null) {
            return Set.of();
        }
        String cacheKey = AuthScopeCacheConstants.orgSetKey(tenantId, refId);
        Instant now = Instant.now();
        CacheEntry hit = cache.get(cacheKey);
        if (hit != null) {
            if (hit.expiresAt().isAfter(now)) {
                return hit.orgIds();
            }
            cache.remove(cacheKey, hit);
        }

        Set<String> resolved = delegate.resolve(tenantId, refId);
        if (resolved == null || resolved.isEmpty()) {
            return Set.of();
        }
        Set<String> immutable = Set.copyOf(resolved);
        evictIfNeeded(now);
        cache.put(cacheKey, new CacheEntry(immutable, now.plus(ttl)));
        return immutable;
    }

    /**
     * 当本地缓存达到容量上限时，优先驱逐已过期条目；若仍满载则清空缓存以防止内存无界增长。
     *
     * @param now 当前时间戳
     */
    private void evictIfNeeded(Instant now) {
        if (cache.size() < maxEntries) {
            return;
        }
        cache.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        if (cache.size() >= maxEntries) {
            cache.clear();
        }
    }
}
