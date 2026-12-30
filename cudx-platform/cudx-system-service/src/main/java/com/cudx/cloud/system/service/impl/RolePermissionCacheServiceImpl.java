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
            log.warn("从 Redis 读取角色权限缓存失败，回退数据库查询: {}", ex.getMessage());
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
                log.warn("回填角色权限缓存至 Redis 失败: {}", ex.getMessage());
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

    /**
     * 从 Redis Hash 中删除单个角色的权限缓存字段。
     *
     * @param tenantId 租户标识
     * @param roleCode 角色编码
     */
    private void doEvictRole(String tenantId, String roleCode) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            redis.opsForHash().delete(buildKey(tenantId), roleCode);
        } catch (Exception ex) {
            log.warn("清理单个角色权限缓存失败: roleCode={}, reason={}", roleCode, ex.getMessage());
        }
    }

    /**
     * 删除指定租户下整张角色权限 Redis Hash 缓存。
     *
     * @param tenantId 租户标识
     */
    private void doEvictAll(String tenantId) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            redis.delete(buildKey(tenantId));
        } catch (Exception ex) {
            log.warn("清理租户全量角色权限缓存失败: tenantId={}, reason={}", tenantId, ex.getMessage());
        }
    }

    /**
     * 直接从数据库查询多角色并集去重后的权限编码列表。
     *
     * @param tenantId 租户标识
     * @param roles    角色编码列表
     * @return 去重有序的权限编码列表
     */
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

    /**
     * 从数据库按角色编码分组查询缺失角色对应的权限编码列表。
     *
     * @param tenantId 租户标识
     * @param roles    未命中缓存的角色编码列表
     * @return 角色编码到权限列表的分组映射
     */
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

    /**
     * 将缓存中的权限 JSON 文本反序列化为权限编码列表，异常时记录告警并返回空列表。
     *
     * @param rawJson 缓存 JSON 字符串
     * @return 权限编码列表
     */
    private List<String> parsePermList(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, new TypeReference<List<String>>() {});
        } catch (Exception ex) {
            log.warn("反序列化缓存的角色权限 JSON 失败: {}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * 将权限编码列表安全序列化为 JSON 字符串，异常时返回空数组文本。
     *
     * @param perms 权限编码列表
     * @return JSON 字符串
     */
    private String writeJsonSafe(List<String> perms) {
        try {
            return objectMapper.writeValueAsString(perms != null ? perms : List.of());
        } catch (Exception ex) {
            log.warn("序列化角色权限 JSON 失败: {}", ex.getMessage());
            return "[]";
        }
    }

    /**
     * 按租户标识拼接角色权限 Redis Hash 键名。
     *
     * @param tenantId 租户标识
     * @return 完整 Redis 键名
     */
    private String buildKey(String tenantId) {
        String safeTenant = (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId.trim();
        return CACHE_KEY_PREFIX + safeTenant;
    }
}
