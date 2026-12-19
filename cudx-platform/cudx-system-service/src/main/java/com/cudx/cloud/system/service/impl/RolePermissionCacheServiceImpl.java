package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.service.RolePermissionCacheService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 基于 Redis Hash 的角色权限缓存实现（支持多角色批量 HMGET、防穿透空列表缓存与 Redis 不可用优雅降级）。
 */
@Slf4j
@Service
public class RolePermissionCacheServiceImpl implements RolePermissionCacheService {

    private static final String CACHE_KEY_PREFIX = "cudx:sys:role-perms:";
    private static final Duration CACHE_TTL = Duration.ofMinutes(30);

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final SysRolePermissionMapper rolePermissionMapper;
    private final ObjectMapper objectMapper;

    public RolePermissionCacheServiceImpl(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            SysRolePermissionMapper rolePermissionMapper,
            ObjectMapper objectMapper
    ) {
        this.redisTemplateProvider = redisTemplateProvider;
        this.rolePermissionMapper = rolePermissionMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<String> getPermissionsForRoles(String tenantId, List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return List.of();
        }
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return queryDbMerged(tenantId, roles);
        }

        String cacheKey = buildKey(tenantId);
        Set<String> merged = new TreeSet<>();
        List<String> missedRoles = new ArrayList<>();

        try {
            HashOperations<String, String, String> hashOps = redis.opsForHash();
            List<String> cachedValues = hashOps.multiGet(cacheKey, roles);
            for (int i = 0; i < roles.size(); i++) {
                String role = roles.get(i);
                String rawJson = (cachedValues != null && i < cachedValues.size()) ? cachedValues.get(i) : null;
                if (rawJson != null) {
                    merged.addAll(parsePermList(rawJson));
                } else {
                    missedRoles.add(role);
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to read role permissions from Redis, falling back to DB: {}", ex.getMessage());
            return queryDbMerged(tenantId, roles);
        }

        if (!missedRoles.isEmpty()) {
            Map<String, List<String>> dbByRole = queryDbGroupedByRole(tenantId, missedRoles);
            Map<String, String> toCache = new LinkedHashMap<>();
            for (String missed : missedRoles) {
                List<String> perms = dbByRole.getOrDefault(missed, List.of());
                merged.addAll(perms);
                toCache.put(missed, writeJsonSafe(perms));
            }
            try {
                redis.opsForHash().putAll(cacheKey, toCache);
                redis.expire(cacheKey, CACHE_TTL);
            } catch (Exception ex) {
                log.warn("Failed to backfill role permissions cache in Redis: {}", ex.getMessage());
            }
        }
        return new ArrayList<>(merged);
    }

    @Override
    public void evictRole(String tenantId, String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return;
        }
        Runnable task = () -> doEvictRole(tenantId, roleCode);
        task.run();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        }
    }

    @Override
    public void evictAll(String tenantId) {
        Runnable task = () -> doEvictAll(tenantId);
        task.run();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        }
    }

    private void doEvictRole(String tenantId, String roleCode) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            redis.opsForHash().delete(buildKey(tenantId), roleCode);
        } catch (Exception ex) {
            log.warn("Failed to evict role permissions cache for role {}: {}", roleCode, ex.getMessage());
        }
    }

    private void doEvictAll(String tenantId) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            redis.delete(buildKey(tenantId));
        } catch (Exception ex) {
            log.warn("Failed to evict all role permissions cache for tenant {}: {}", tenantId, ex.getMessage());
        }
    }

    private List<String> queryDbMerged(String tenantId, List<String> roles) {
        return rolePermissionMapper.selectList(
                        new LambdaQueryWrapper<SysRolePermissionEntity>()
                                .eq(SysRolePermissionEntity::getTenantId, tenantId)
                                .in(SysRolePermissionEntity::getRoleCode, roles)
                                .orderByAsc(SysRolePermissionEntity::getPermCode)
                ).stream()
                .map(SysRolePermissionEntity::getPermCode)
                .distinct()
                .toList();
    }

    private Map<String, List<String>> queryDbGroupedByRole(String tenantId, List<String> roles) {
        List<SysRolePermissionEntity> rows = rolePermissionMapper.selectList(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, tenantId)
                        .in(SysRolePermissionEntity::getRoleCode, roles)
                        .orderByAsc(SysRolePermissionEntity::getPermCode)
        );
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        for (SysRolePermissionEntity row : rows) {
            grouped.computeIfAbsent(row.getRoleCode(), k -> new ArrayList<>()).add(row.getPermCode());
        }
        return grouped;
    }

    private List<String> parsePermList(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, new TypeReference<List<String>>() {});
        } catch (Exception ex) {
            log.warn("Failed to deserialize cached role permissions JSON: {}", ex.getMessage());
            return List.of();
        }
    }

    private String writeJsonSafe(List<String> perms) {
        try {
            return objectMapper.writeValueAsString(perms != null ? perms : List.of());
        } catch (Exception ex) {
            log.warn("Failed to serialize role permissions JSON: {}", ex.getMessage());
            return "[]";
        }
    }

    private String buildKey(String tenantId) {
        String safeTenant = (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId.trim();
        return CACHE_KEY_PREFIX + safeTenant;
    }
}
