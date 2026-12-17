package com.cudx.cloud.system.service;

import java.util.List;

/**
 * 角色功能权限编码缓存服务，避免高频鉴权请求重复查询 {@code sys_role_permission} 表。
 */
public interface RolePermissionCacheService {

    /**
     * 批量解析指定角色集合拥有的全部去重权限编码（优先读取 Redis 缓存，未命中时回源数据库并回填）。
     *
     * @param tenantId 租户标识
     * @param roles    已规范化的角色编码列表
     * @return 去重且按字典序排序的权限编码列表
     */
    List<String> getPermissionsForRoles(String tenantId, List<String> roles);

    /**
     * 失效指定角色的权限缓存（在事务提交后同步清理，防止并发读入脏数据）。
     *
     * @param tenantId 租户标识
     * @param roleCode 角色编码
     */
    void evictRole(String tenantId, String roleCode);

    /**
     * 失效指定租户下全部角色的权限缓存（用于删除菜单级联清理多角色授权等场景）。
     *
     * @param tenantId 租户标识
     */
    void evictAll(String tenantId);
}
