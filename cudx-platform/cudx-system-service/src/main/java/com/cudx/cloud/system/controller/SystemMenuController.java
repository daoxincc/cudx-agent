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

    /**
     * 构造方法，注入 RBAC 业务服务。
     *
     * @param rbacService 系统 RBAC 服务
     */
    public SystemMenuController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    /**
     * 新增或更新菜单/按钮权限请求参数。
     *
     * @param permCode   权限编码
     * @param permName   菜单或按钮名称
     * @param permType   权限类型（DIR/MENU/BUTTON）
     * @param parentCode 父级权限编码
     * @param routePath  前端路由路径
     * @param component  前端视图组件名
     * @param linkType   链接类型（INTERNAL/IFRAME/EXTERNAL）
     * @param linkUrl    外链地址（http/https）
     * @param icon       菜单图标名称
     * @param visible    是否可见
     * @param status     状态（ACTIVE/DISABLED）
     * @param sortOrder  排序号
     */
    public record SaveMenuRequest(
            String permCode,
            String permName,
            String permType,
            String parentCode,
            String routePath,
            String component,
            String linkType,
            String linkUrl,
            String icon,
            Boolean visible,
            String status,
            Integer sortOrder
    ) {}

    /**
     * 获取完整菜单与按钮权限树（供菜单管理页及角色授权树形勾选使用）。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @return 完整菜单与按钮权限树
     */
    @GetMapping
    public R<List<SystemRbacService.MenuTreeNode>> listMenuTree(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:menus", "sys:menu:manage", "sys:role:manage", "sys:role:auth");
        return R.ok(rbacService.listFullMenuTree());
    }

    /**
     * 新增菜单或按钮权限节点。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param req         新增菜单请求体
     * @return 新创建的菜单树节点
     */
    @PostMapping
    public R<SystemRbacService.MenuTreeNode> createMenu(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestBody SaveMenuRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:menu:create");
        return R.ok(rbacService.createMenu(toSaveMenuCommand(req)));
    }

    /**
     * 更新指定菜单或按钮权限节点。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param id          菜单权限节点 ID
     * @param req         更新菜单请求体
     * @return 更新后的菜单树节点
     */
    @PutMapping("/{id}")
    public R<SystemRbacService.MenuTreeNode> updateMenu(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id,
            @RequestBody SaveMenuRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:menu:edit");
        return R.ok(rbacService.updateMenu(id, toSaveMenuCommand(req)));
    }

    /**
     * 将接口请求对象转换为保存菜单命令对象并补齐默认值。
     *
     * @param req 接口层保存菜单请求
     * @return 服务层保存菜单命令
     */
    private SystemRbacService.SaveMenuCommand toSaveMenuCommand(SaveMenuRequest req) {
        return new SystemRbacService.SaveMenuCommand(
                req.permCode(), req.permName(), req.permType(), req.parentCode(),
                req.routePath(), req.component(), req.linkType(), req.linkUrl(), req.icon(),
                req.visible() == null || req.visible(),
                req.status(), req.sortOrder() != null ? req.sortOrder() : 0
        );
    }

    /**
     * 删除指定菜单或按钮权限节点及其所有子节点。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param id          菜单权限节点 ID
     * @return 空结果响应
     */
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
