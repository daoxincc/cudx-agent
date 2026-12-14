package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 基于 Redis Hash ({@code cudx:sys:user:name}) 的用户 ID -> 名称缓存实现。
 */
@Service
public class UserNameCacheServiceImpl implements UserNameCacheService {

    private static final Logger log = LoggerFactory.getLogger(UserNameCacheServiceImpl.class);
    private static final String USER_NAME_HASH_KEY = "cudx:sys:user:name";

    private final StringRedisTemplate redisTemplate;
    private final SysUserMapper userMapper;

    /**
     * 构造方法，注入 Redis 模板与用户数据访问接口。
     *
     * @param redisTemplate 字符串 Redis 操作模板
     * @param userMapper    系统用户 Mapper
     */
    public UserNameCacheServiceImpl(StringRedisTemplate redisTemplate, SysUserMapper userMapper) {
        this.redisTemplate = redisTemplate;
        this.userMapper = userMapper;
    }

    /**
     * 应用就绪后将全量用户 ID 与展示名称预热至 Redis Hash，异常时仅记录告警。
     */
    @EventListener(ApplicationReadyEvent.class)
    @Override
    public void warmUpAll() {
        try {
            List<SysUserEntity> users = userMapper.selectList(
                    new LambdaQueryWrapper<SysUserEntity>()
                            .select(SysUserEntity::getId, SysUserEntity::getNickname, SysUserEntity::getUsername)
            );
            if (users.isEmpty()) {
                return;
            }
            Map<String, String> entries = new HashMap<>(users.size());
            for (SysUserEntity u : users) {
                if (u.getId() != null) {
                    entries.put(u.getId().toString(), resolveDisplayName(u));
                }
            }
            if (!entries.isEmpty()) {
                redisTemplate.opsForHash().putAll(USER_NAME_HASH_KEY, entries);
                log.info("Warmed up {} user id->name entries into Redis hash '{}'", entries.size(), USER_NAME_HASH_KEY);
            }
        } catch (Exception ex) {
            log.warn("Failed to warm up user names into Redis (will fallback to DB on demand): {}", ex.getMessage());
        }
    }

    /**
     * 写入或刷新单个用户的名称缓存。
     *
     * @param userId      用户 ID
     * @param displayName 用户展示名称
     */
    @Override
    public void putUserName(UUID userId, String displayName) {
        if (userId == null || !StringUtils.hasText(displayName)) {
            return;
        }
        try {
            redisTemplate.opsForHash().put(USER_NAME_HASH_KEY, userId.toString(), displayName.trim());
        } catch (Exception ex) {
            log.warn("Failed to put userId={} into Redis hash '{}': {}", userId, USER_NAME_HASH_KEY, ex.getMessage());
        }
    }

    /**
     * 从 Redis Hash 中移除单个用户的名称缓存。
     *
     * @param userId 用户 ID
     */
    @Override
    public void evictUserName(UUID userId) {
        if (userId == null) {
            return;
        }
        try {
            redisTemplate.opsForHash().delete(USER_NAME_HASH_KEY, userId.toString());
        } catch (Exception ex) {
            log.warn("Failed to evict userId={} from Redis hash '{}': {}", userId, USER_NAME_HASH_KEY, ex.getMessage());
        }
    }

    /**
     * 批量查询用户名称，优先读取 Redis Hash，未命中或 Redis 异常时回源数据库并回填缓存。
     *
     * @param userIds 用户 ID 集合
     * @return 用户 ID 到展示名称的映射表
     */
    @Override
    public Map<UUID, String> batchGetUserNames(Collection<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> distinctIds = userIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (distinctIds.isEmpty()) {
            return Map.of();
        }

        Map<UUID, String> result = new LinkedHashMap<>();
        List<UUID> missingIds = new ArrayList<>();

        try {
            HashOperations<String, String, String> hashOps = redisTemplate.opsForHash();
            List<String> keys = distinctIds.stream().map(UUID::toString).toList();
            List<String> cachedValues = hashOps.multiGet(USER_NAME_HASH_KEY, keys);
            for (int i = 0; i < distinctIds.size(); i++) {
                UUID uid = distinctIds.get(i);
                String val = (cachedValues != null && i < cachedValues.size()) ? cachedValues.get(i) : null;
                if (StringUtils.hasText(val)) {
                    result.put(uid, val);
                } else {
                    missingIds.add(uid);
                }
            }
        } catch (Exception ex) {
            log.warn("Redis HMGET failed for '{}', falling back to DB: {}", USER_NAME_HASH_KEY, ex.getMessage());
            missingIds.clear();
            missingIds.addAll(distinctIds);
        }

        if (!missingIds.isEmpty()) {
            List<SysUserEntity> dbUsers = userMapper.selectList(
                    new LambdaQueryWrapper<SysUserEntity>()
                            .select(SysUserEntity::getId, SysUserEntity::getNickname, SysUserEntity::getUsername)
                            .in(SysUserEntity::getId, missingIds)
            );
            Map<String, String> toCache = new HashMap<>(dbUsers.size());
            for (SysUserEntity u : dbUsers) {
                String name = resolveDisplayName(u);
                result.put(u.getId(), name);
                toCache.put(u.getId().toString(), name);
            }
            if (!toCache.isEmpty()) {
                try {
                    redisTemplate.opsForHash().putAll(USER_NAME_HASH_KEY, toCache);
                } catch (Exception ex) {
                    log.warn("Failed to backfill {} user names to Redis: {}", toCache.size(), ex.getMessage());
                }
            }
        }

        return result;
    }

    /**
     * 解析用户展示名称，优先使用昵称，昵称为空时回退至用户名。
     *
     * @param u 系统用户实体
     * @return 规范化后的用户展示名称
     */
    private String resolveDisplayName(SysUserEntity u) {
        if (StringUtils.hasText(u.getNickname())) {
            return u.getNickname().trim();
        }
        return u.getUsername() != null ? u.getUsername().trim() : "";
    }
}
