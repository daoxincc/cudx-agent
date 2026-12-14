package com.cudx.cloud.common.security;

import java.util.Set;

/**
 * 当前请求的已认证用户上下文（由网关注入的统一身份与权限请求头解析生成）。
 */
public record UserContext(
        String userId,
        String username,
        String tenantId,
        Set<String> roles,
        Set<String> permissions,
        boolean admin
) {
    /**
     * 判断当前上下文是否包含有效已认证用户。
     *
     * @return 已认证返回 {@code true}，否则返回 {@code false}
     */
    public boolean isAuthenticated() {
        return userId != null && !userId.isBlank();
    }

    /**
     * 判断当前用户是否具备指定权限码中的任意一项。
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
     * 判断当前用户是否同时具备指定的全部权限码。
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
