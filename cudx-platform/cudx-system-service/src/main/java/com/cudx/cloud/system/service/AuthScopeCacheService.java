package com.cudx.cloud.system.service;

import com.cudx.cloud.common.security.AuthScopeSnapshot;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 动态数据权限与 RBAC 权限快照缓存及版本号失效服务。
 * <p>
 * 负责维护租户级与单用户级权限版本号、写入用户激活组织权威权限快照及大组织集合内容寻址缓存，
 * 并在角色/权限/数据范围/组织树/用户状态或任职变更提交后立即推进版本号，实现网关秒级生效。
 */
public interface AuthScopeCacheService {

    /**
     * 读取指定租户与用户当前的复合权限版本号（{@code tenantVer:userVer}）。
     *
     * @param tenantId 租户标识
     * @param userId   用户主键 ID
     * @return 复合版本号字符串
     */
    String currentVersion(String tenantId, UUID userId);

    /**
     * 当组织 ID 集合大小超过内联阈值时，计算内容寻址引用 ID 并写入 Redis；否则返回空串。
     *
     * @param tenantId      租户标识
     * @param allowedOrgIds 允许访问的组织 ID 字符串集合
     * @return 超阈值时返回 24 位十六进制引用 ID，未超阈值返回空串
     */
    String storeOrgSetIfLarge(String tenantId, Collection<String> allowedOrgIds);

    /**
     * 将用户激活组织下的最新权威权限快照写入 Redis（同时确保超阈值的大组织集合引用已同步落盘）。
     *
     * @param tenantId    租户标识
     * @param userId      用户主键 ID
     * @param activeOrgId 当前激活组织 ID（可为 {@code null}）
     * @param snapshot    待缓存的权限快照
     */
    void cacheSnapshot(String tenantId, UUID userId, UUID activeOrgId, AuthScopeSnapshot snapshot);

    /**
     * 按内容寻址引用 ID 读取大组织集合列表（供无 Redis 依赖的微服务通过内部接口回源）。
     *
     * @param tenantId 租户标识
     * @param refId    内容寻址引用 ID
     * @return 组织 UUID 字符串列表；未命中时返回空列表
     */
    List<String> getOrgSet(String tenantId, String refId);

    /**
     * 递增指定租户的权限结构版本号（角色权限/数据范围/删除角色/组织树变更后调用，事务提交后生效）。
     *
     * @param tenantId 租户标识
     */
    void invalidateTenant(String tenantId);

    /**
     * 递增指定用户的单用户权限版本号（用户状态禁用/删除/任职变更后调用，事务提交后生效）。
     *
     * @param tenantId 租户标识
     * @param userId   用户主键 ID
     */
    void invalidateUser(String tenantId, UUID userId);
}
