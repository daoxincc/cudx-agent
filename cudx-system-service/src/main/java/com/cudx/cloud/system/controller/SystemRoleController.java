package com.cudx.cloud.system.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.system.service.SystemRbacService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 角色、功能权限与技能授权白名单管理接口。
 */
@Tag(name = "角色授权", description = "角色管理、功能权限授权与 Agent 技能白名单授权")
@RestController
@RequestMapping("/api/v1/roles")
public class SystemRoleController {

    private final SystemRbacService rbacService;

    public SystemRoleController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    public record CreateRoleRequest(String roleCode, String roleName, String description) {}
    public record UpdateRoleSkillsRequest(List<String> skillNames) {}
    public record UpdateRolePermissionsRequest(List<String> permCodes) {}

    @GetMapping
    public R<List<SystemRbacService.RoleItem>> listRoles(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:roles", "menu:system:users", "sys:role:manage", "sys:user:manage", "sys:skill:grant");
        return R.ok(rbacService.listRoles());
    }

    @PostMapping
    public R<SystemRbacService.RoleItem> createRole(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestBody CreateRoleRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:role:create");
        return R.ok(rbacService.createRole(req.roleCode(), req.roleName(), req.description()));
    }

    @PutMapping("/{roleCode}/permissions")
    public R<List<String>> updateRolePermissions(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable String roleCode,
            @RequestBody UpdateRolePermissionsRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:role:edit", "sys:role:auth", "sys:role:manage");
        return R.ok(rbacService.updateRolePermissions(roleCode, req.permCodes()));
    }

    @PutMapping("/{roleCode}/skills")
    public R<List<String>> updateRoleSkills(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_NAME, required = false) String operator,
            @PathVariable String roleCode,
            @RequestBody UpdateRoleSkillsRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:skill:grant", "sys:role:edit", "sys:role:auth");
        return R.ok(rbacService.updateRoleSkills(roleCode, req.skillNames(), operator));
    }

    @DeleteMapping("/{roleCode}")
    public R<Void> deleteRole(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable String roleCode
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:role:delete");
        rbacService.deleteRole(roleCode);
        return R.ok(null);
    }

    /**
     * 供运行期引擎 {@code cudx-agent-runtime} 内部调用，解析指定角色集合允许使用的技能白名单。
     */
    @GetMapping("/allowed-skills")
    public R<SystemRbacService.AllowedSkillsResult> resolveAllowedSkills(
            @RequestParam(name = "roles", required = false) List<String> roles
    ) {
        return R.ok(rbacService.resolveAllowedSkills(roles));
    }
}
