package com.cudx.cloud.common.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 当前请求的已认证用户上下文（由网关注入的统一身份、激活组织与权限请求头解析生成）。
 *
 * @param userId        用户主键 ID
 * @param username      登录用户名
 * @param tenantId      租户标识
 * @param roles         当前激活组织下的角色编码集合
 * @param permissions   当前激活组织下的功能权限码集合
 * @param admin         当前激活组织下是否具备管理员角色
 * @param activeOrgId   当前激活组织 UUID 字符串
 * @param activeOrgCode 当前激活组织编码
 * @param dataScope     当前激活组织下生效的数据权限范围
 * @param allowedOrgIds 当前激活组织下允许访问的组织 UUID 字符串集合
 * @param allowedOrgRef 大组织集合外置引用 ID（超阈值时保留用于下游内部调用透传，防 HTTP 431 溢出）
 */
public record UserContext(
        String userId,
        String username,
        String tenantId,
        Set<String> roles,
        Set<String> permissions,
        boolean admin,
        String activeOrgId,
        String activeOrgCode,
        DataScopeType dataScope,
        Set<String> allowedOrgIds,
        String allowedOrgRef
) {
    private static final Logger log = LoggerFactory.getLogger(UserContext.class);

    /**
     * 向后兼容 10 参构造器（未携带大组织外置引用 ID）。
     */
    public UserContext(
            String userId,
            String username,
            String tenantId,
            Set<String> roles,
            Set<String> permissions,
            boolean admin,
            String activeOrgId,
            String activeOrgCode,
            DataScopeType dataScope,
            Set<String> allowedOrgIds) {
        this(userId, username, tenantId, roles, permissions, admin,
                activeOrgId, activeOrgCode, dataScope, allowedOrgIds, null);
    }

    /**
     * 向后兼容 6 参构造器（未携带组织与数据权限信息时默认最小权限 {@link DataScopeType#SELF}）。
     */
    public UserContext(
            String userId,
            String username,
            String tenantId,
            Set<String> roles,
            Set<String> permissions,
            boolean admin) {
        this(userId, username, tenantId, roles, permissions, admin,
                null, null, admin ? DataScopeType.ALL : DataScopeType.SELF, Set.of(), null);
    }

    /**
     * 判断当前上下文是否包含有效已认证用户。
     *
     * @return 已认证返回 {@code true}，否则返回 {@code false}
     */
    public boolean isAuthenticated() {
        return userId != null && !userId.isBlank();
    }

    /**
     * 解析当前激活组织 ID 为 {@link UUID}，为空或非法时返回 {@code null}。
     *
     * @return 激活组织 UUID
     */
    public UUID activeOrgUuid() {
        if (activeOrgId == null || activeOrgId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(activeOrgId.trim());
        } catch (IllegalArgumentException ex) {
            log.debug("Invalid activeOrgId UUID '{}': {}", activeOrgId, ex.getMessage());
            return null;
        }
    }

    /**
     * 解析允许访问的组织 ID 集合为 {@link UUID} 集合。
     *
     * @return 允许访问的组织 UUID 集合
     */
    public Set<UUID> allowedOrgUuids() {
        Set<UUID> result = new LinkedHashSet<>();
        if (allowedOrgIds != null) {
            for (String id : allowedOrgIds) {
                if (id != null && !id.isBlank()) {
                    try {
                        result.add(UUID.fromString(id.trim()));
                    } catch (IllegalArgumentException ex) {
                        log.debug("Skip invalid allowedOrgId UUID '{}': {}", id, ex.getMessage());
                    }
                }
            }
        }
        UUID active = activeOrgUuid();
        DataScopeType scope = effectiveDataScope();
        if (result.isEmpty() && active != null
                && (scope == DataScopeType.ORG || scope == DataScopeType.ORG_AND_CHILD)) {
            result.add(active);
        }
        return Set.copyOf(result);
    }

    /**
     * 判断目标记录的创建人或归属用户标识是否匹配当前登录用户（兼容存储 {@code userId} 或 {@code username} 的业务表）。
     *
     * @param creatorId 记录创建人或归属用户标识
     * @return 匹配返回 {@code true}
     */
    public boolean matchesCreator(String creatorId) {
        if (creatorId == null || creatorId.isBlank()) {
            return false;
        }
        String trimmed = creatorId.trim();
        if (userId != null && !userId.isBlank() && trimmed.equals(userId.trim())) {
            return true;
        }
        return username != null && !username.isBlank() && trimmed.equals(username.trim());
    }

    /**
     * 获取当前有效数据权限范围（当前激活组织具备管理员身份时视为 {@link DataScopeType#ALL}）。
     *
     * @return 有效数据权限枚举
     */
    public DataScopeType effectiveDataScope() {
        if (admin) {
            return DataScopeType.ALL;
        }
        return dataScope != null ? dataScope : DataScopeType.SELF;
    }

    /**
     * 判断当前激活组织下是否可访问本租户全部组织数据。
     *
     * @return 可访问全部组织返回 {@code true}
     */
    public boolean canAccessAllOrgs() {
        return effectiveDataScope() == DataScopeType.ALL;
    }

    /**
     * 判断当前激活组织下是否具备指定权限码中的任意一项。
     *
     * @param required 所需权限码列表
     * @return 具备任一权限（或入参为空）返回 {@code true}，否则返回 {@code false}
     */
    public boolean hasAnyPermission(String... required) {
        if (required == null || required.length == 0) {
            return true;
        }
        if (permissions == null || permissions.isEmpty()) {
            return false;
        }
        for (String perm : required) {
            if (perm != null && permissions.contains(perm)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断当前激活组织下是否同时具备指定的全部权限码。
     *
     * @param required 所需权限码列表
     * @return 全部满足（或入参为空）返回 {@code true}，否则返回 {@code false}
     */
    public boolean hasAllPermissions(String... required) {
        if (required == null || required.length == 0) {
            return true;
        }
        if (permissions == null || permissions.isEmpty()) {
            return false;
        }
        for (String perm : required) {
            if (perm == null || !permissions.contains(perm)) {
                return false;
            }
        }
        return true;
    }
}
