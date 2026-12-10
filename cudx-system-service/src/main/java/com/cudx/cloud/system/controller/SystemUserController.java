package com.cudx.cloud.system.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.system.service.SystemRbacService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * 系统管理 — 用户与权限字典管理接口。
 */
@RestController
@RequestMapping("/api/v1/system")
public class SystemUserController {

    private final SystemRbacService rbacService;

    public SystemUserController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    public record CreateUserRequest(
            String username,
            String password,
            String nickname,
            String email,
            List<String> roleCodes
    ) {}

    public record UpdateUserRequest(
            String nickname,
            String email,
            String status,
            String newPassword
    ) {}

    public record UpdateUserRolesRequest(List<String> roleCodes) {}

    @GetMapping("/users")
    public R<List<SystemRbacService.UserItem>> listUsers(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:users", "sys:user:manage");
        return R.ok(rbacService.listUsers());
    }

    @PostMapping("/users")
    public R<SystemRbacService.UserItem> createUser(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestBody CreateUserRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:user:create");
        return R.ok(rbacService.createUser(
                req.username(), req.password(), req.nickname(), req.email(), req.roleCodes()
        ));
    }

    @PutMapping("/users/{id}")
    public R<Void> updateUser(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id,
            @RequestBody UpdateUserRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:user:edit");
        rbacService.updateUser(id, req.nickname(), req.email(), req.status(), req.newPassword());
        return R.ok(null);
    }

    @PutMapping("/users/{id}/roles")
    public R<List<String>> updateUserRoles(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id,
            @RequestBody UpdateUserRolesRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:user:edit");
        return R.ok(rbacService.updateUserRoles(id, req.roleCodes()));
    }

    @DeleteMapping("/users/{id}")
    public R<Void> deleteUser(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ID, required = false) String operatorUserId,
            @PathVariable UUID id
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:user:delete");
        rbacService.deleteUser(id, operatorUserId);
        return R.ok(null);
    }

    @GetMapping("/permissions")
    public R<List<SystemRbacService.PermissionItem>> listPermissions(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:roles", "sys:role:manage", "sys:role:auth");
        return R.ok(rbacService.listPermissions());
    }
}
