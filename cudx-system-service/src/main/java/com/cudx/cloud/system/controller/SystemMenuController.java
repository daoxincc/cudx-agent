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
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 系统管理 — 菜单与按钮权限树管理接口。
 */
@Tag(name = "菜单管理", description = "系统目录、动态路由菜单与按钮权限树管理")
@RestController
@RequestMapping("/api/v1/system/menus")
public class SystemMenuController {

    private final SystemRbacService rbacService;

    public SystemMenuController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    public record SaveMenuRequest(
            String permCode,
            String permName,
            String permType,
            String parentCode,
            String routePath,
            String component,
            String icon,
            Boolean visible,
            String status,
            Integer sortOrder
    ) {}

    /**
     * 获取完整菜单与按钮权限树（供菜单管理页及角色授权树形勾选使用）。
     */
    @GetMapping
    public R<List<SystemRbacService.MenuTreeNode>> listMenuTree(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:menus", "sys:menu:manage", "sys:role:manage", "sys:role:auth");
        return R.ok(rbacService.listFullMenuTree());
    }

    @PostMapping
    public R<SystemRbacService.MenuTreeNode> createMenu(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestBody SaveMenuRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:menu:create");
        return R.ok(rbacService.createMenu(
                req.permCode(), req.permName(), req.permType(), req.parentCode(),
                req.routePath(), req.component(), req.icon(),
                req.visible() == null || req.visible(),
                req.status(), req.sortOrder() != null ? req.sortOrder() : 0
        ));
    }

    @PutMapping("/{id}")
    public R<SystemRbacService.MenuTreeNode> updateMenu(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id,
            @RequestBody SaveMenuRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:menu:edit");
        return R.ok(rbacService.updateMenu(
                id, req.permName(), req.permType(), req.parentCode(),
                req.routePath(), req.component(), req.icon(),
                req.visible() == null || req.visible(),
                req.status(), req.sortOrder() != null ? req.sortOrder() : 0
        ));
    }

    @DeleteMapping("/{id}")
    public R<Void> deleteMenu(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:menu:delete");
        rbacService.deleteMenu(id);
        return R.ok(null);
    }
}
