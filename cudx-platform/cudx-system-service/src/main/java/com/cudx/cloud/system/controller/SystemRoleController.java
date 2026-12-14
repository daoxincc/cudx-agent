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
import java.util.UUID;

/**
 * 角色、功能权限与技能授权白名单管理接口。
 */
@Tag(name = "角色授权", description = "角色管理、功能权限授权与 Agent 技能白名单授权")
@RestController
@RequestMapping("/api/v1/roles")
public class SystemRoleController {

    private final SystemRbacService rbacService;

    /**
     * 构造方法，注入 RBAC 业务服务。
     *
     * @param rbacService 系统 RBAC 服务
     */
    public SystemRoleController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    /**
     * 新增角色请求参数。
     *
     * @param roleCode     角色编码
     * @param roleName     角色名称
     * @param description  角色描述
     * @param dataScope    数据权限范围（默认 ORG_AND_CHILD）
     * @param customOrgIds 自定义数据权限组织 ID 列表
     */
    public record CreateRoleRequest(
            String roleCode,
            String roleName,
            String description,
            String dataScope,
            List<UUID> customOrgIds
    ) {}

    /**
     * 更新角色数据权限范围请求参数。
     *
     * @param dataScope    目标数据权限范围（ALL/ORG_AND_CHILD/CUSTOM/ORG/SELF）
     * @param customOrgIds 自定义数据权限组织 ID 列表
     */
    public record UpdateRoleDataScopeRequest(String dataScope, List<UUID> customOrgIds) {}

    /**
     * 更新角色技能白名单请求参数。
     *
     * @param skillNames 授权的技能名称列表
     */
    public record UpdateRoleSkillsRequest(List<String> skillNames) {}

    /**
     * 更新角色功能权限请求参数。
     *
     * @param permCodes 授权的权限编码列表
     */
    public record UpdateRolePermissionsRequest(List<String> permCodes) {}

    /**
     * 查询所有角色及其已绑定的功能权限和技能白名单。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @return 角色列表
     */
    @GetMapping
    public R<List<SystemRbacService.RoleItem>> listRoles(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:roles", "menu:system:users", "sys:role:manage", "sys:user:manage", "sys:skill:grant");
        return R.ok(rbacService.listRoles());
    }

    /**
     * 新增系统角色。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param req         新增角色请求体
     * @return 新创建的角色信息
     */
    @PostMapping
    public R<SystemRbacService.RoleItem> createRole(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestBody CreateRoleRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:role:create");
        return R.ok(rbacService.createRole(new SystemRbacService.CreateRoleCommand(
                req.roleCode(), req.roleName(), req.description(), req.dataScope(), req.customOrgIds()
        )));
    }

    /**
     * 更新指定角色的数据权限范围及自定义组织集合。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param roleCode    目标角色编码
     * @param req         数据权限配置请求体
     * @return 更新后的角色信息
     */
    @PutMapping("/{roleCode}/data-scope")
    public R<SystemRbacService.RoleItem> updateRoleDataScope(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable String roleCode,
            @RequestBody UpdateRoleDataScopeRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:role:edit", "sys:role:auth", "sys:role:manage");
        return R.ok(rbacService.updateRoleDataScope(roleCode, req.dataScope(), req.customOrgIds()));
    }

    /**
     * 全量替换指定角色的功能与菜单权限集合。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param roleCode    目标角色编码
     * @param req         权限编码集合请求体
     * @return 更新后的权限编码列表
     */
    @PutMapping("/{roleCode}/permissions")
    public R<List<String>> updateRolePermissions(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable String roleCode,
            @RequestBody UpdateRolePermissionsRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:role:edit", "sys:role:auth", "sys:role:manage");
        return R.ok(rbacService.updateRolePermissions(roleCode, req.permCodes()));
    }

    /**
     * 全量替换指定角色可使用的 Agent 技能白名单。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param operator    操作人用户名请求头
     * @param roleCode    目标角色编码
     * @param req         技能名称集合请求体
     * @return 更新后的技能名称列表
     */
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

    /**
     * 删除指定角色及其关联的用户绑定、权限与技能授权记录。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param roleCode    目标角色编码
     * @return 空结果响应
     */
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
     *
     * @param roles 角色编码列表
     * @return 允许使用的技能白名单及管理员标识
     */
    @GetMapping("/allowed-skills")
    public R<SystemRbacService.AllowedSkillsResult> resolveAllowedSkills(
            @RequestParam(name = "roles", required = false) List<String> roles
    ) {
        return R.ok(rbacService.resolveAllowedSkills(roles));
    }
}
