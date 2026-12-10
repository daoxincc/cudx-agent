package com.cudx.cloud.system.service;

import com.cudx.cloud.common.api.PageResult;

import java.util.List;
import java.util.UUID;

/**
 * 系统管理服务 RBAC 业务接口：用户、角色、动态菜单/按钮权限树、技能白名单与登录认证。
 */
public interface SystemRbacService {

    record MenuTreeNode(
            UUID id,
            String permCode,
            String permName,
            String permType,
            String parentCode,
            String routePath,
            String component,
            String icon,
            boolean visible,
            String status,
            int sortOrder,
            List<String> buttons,
            List<MenuTreeNode> children
    ) {}

    record UserProfile(
            UUID id,
            String username,
            String nickname,
            String email,
            String status,
            boolean isAdmin,
            List<String> roles,
            List<String> permissions,
            List<String> allowedSkills,
            List<MenuTreeNode> menus
    ) {}

    record LoginResult(
            String accessToken,
            long expiresIn,
            UserProfile user
    ) {}

    record UserItem(
            UUID id,
            String username,
            String nickname,
            String email,
            String status,
            List<String> roleCodes,
            String createdAt
    ) {}

    record UserOption(
            UUID id,
            String username,
            String nickname,
            String status
    ) {}

    record PermissionItem(
            UUID id,
            String permCode,
            String permName,
            String permType,
            String parentCode,
            int sortOrder
    ) {}

    record RoleItem(
            UUID id,
            String roleCode,
            String roleName,
            String description,
            boolean isAdmin,
            List<String> permCodes,
            List<String> skillNames
    ) {}

    record AllowedSkillsResult(
            List<String> roles,
            boolean isAdmin,
            List<String> skillNames
    ) {}

    LoginResult login(String username, String password);

    UserProfile getUserProfile(String userIdStr);

    LoginResult refreshSession(String userIdStr);

    void changePassword(String userIdStr, String oldPassword, String newPassword);

    List<UserItem> listUsers();

    PageResult<UserItem> pageUsers(String keyword, String status, String roleCode, int pageNum, int pageSize);

    List<UserOption> listUserOptions(String keyword, List<UUID> ids, String status, int limit);

    UserItem createUser(String username, String password, String nickname, String email, List<String> roleCodes);

    void updateUser(UUID userId, String nickname, String email, String status, String newPassword);

    List<String> updateUserRoles(UUID userId, List<String> roleCodes);

    void deleteUser(UUID userId, String operatorUserId);

    List<PermissionItem> listPermissions();

    List<MenuTreeNode> listFullMenuTree();

    List<MenuTreeNode> resolveAuthorizedMenuTree(List<String> grantedPermissions, boolean isAdmin);

    MenuTreeNode createMenu(
            String rawPermCode,
            String permName,
            String rawPermType,
            String parentCode,
            String routePath,
            String component,
            String icon,
            boolean visible,
            String rawStatus,
            int sortOrder
    );

    MenuTreeNode updateMenu(
            UUID id,
            String permName,
            String rawPermType,
            String parentCode,
            String routePath,
            String component,
            String icon,
            boolean visible,
            String rawStatus,
            int sortOrder
    );

    void deleteMenu(UUID id);

    List<RoleItem> listRoles();

    RoleItem createRole(String rawRoleCode, String roleName, String description);

    List<String> updateRolePermissions(String rawRoleCode, List<String> permCodes);

    List<String> updateRoleSkills(String rawRoleCode, List<String> skillNames, String operator);

    void deleteRole(String rawRoleCode);

    AllowedSkillsResult resolveAllowedSkills(List<String> rawRoles);

    List<String> resolvePermissionsForRoles(List<String> rawRoles);

    void requireAdminOrPermission(String rolesHeader, String... requiredPermissions);
}
