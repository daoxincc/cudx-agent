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
    public boolean isAuthenticated() {
        return userId != null && !userId.isBlank();
    }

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
