package com.cudx.cloud.system.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.system.dto.UserPageQuery;
import com.cudx.cloud.system.service.SystemRbacService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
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
 * 系统管理 — 用户与权限字典管理接口。
 */
@Tag(name = "用户管理", description = "用户分页检索、增删改查、角色绑定与权限字典")
@RestController
@RequestMapping("/api/v1/system")
public class SystemUserController {

    private final SystemRbacService rbacService;

    /**
     * 构造方法，注入 RBAC 业务服务。
     *
     * @param rbacService 系统 RBAC 服务
     */
    public SystemUserController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    /**
     * 新增用户请求参数。
     *
     * @param username    登录用户名
     * @param password    初始密码
     * @param nickname    用户昵称
     * @param email       电子邮箱
     * @param roleCodes   兼容旧版：仅传角色编码列表
     * @param assignments 推荐新版：多组织任职配置列表
     */
    public record CreateUserRequest(
            String username,
            String password,
            String nickname,
            String email,
            List<String> roleCodes,
            List<SystemRbacService.UserAssignmentCommand> assignments
    ) {}

    /**
     * 更新用户基础信息请求参数。
     *
     * @param nickname    用户昵称
     * @param email       电子邮箱
     * @param status      账号状态（ACTIVE/DISABLED）
     * @param newPassword 重置密码（为空时不修改）
     */
    public record UpdateUserRequest(
            String nickname,
            String email,
            String status,
            String newPassword
    ) {}

    /**
     * 更新用户多组织任职请求参数。
     *
     * @param assignments 目标任职列表
     */
    public record UpdateUserAssignmentsRequest(List<SystemRbacService.UserAssignmentCommand> assignments) {}

    /**
     * 更新用户角色绑定请求参数（兼容旧接口）。
     *
     * @param roleCodes 目标角色编码列表
     */
    public record UpdateUserRolesRequest(List<String> roleCodes) {}

    /**
     * 分页查询用户列表。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param query       分页与筛选查询参数
     * @return 用户分页结果
     */
    @GetMapping("/users")
    public R<PageResult<SystemRbacService.UserItem>> listUsers(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @ModelAttribute UserPageQuery query
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:users", "sys:user:manage");
        return R.ok(rbacService.pageUsers(query));
    }

    /**
     * 通用选人组件下拉接口（脱敏仅返回 id/username/nickname/status，登录态即可访问）。
     *
     * @param keyword 模糊搜索关键字
     * @param ids     按指定用户 ID 集合精确回显
     * @param status  账号状态筛选条件
     * @param limit   最大返回条数
     * @return 脱敏用户下拉选项列表
     */
    @GetMapping("/users/options")
    public R<List<SystemRbacService.UserOption>> listUserOptions(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "ids", required = false) List<UUID> ids,
            @RequestParam(value = "status", defaultValue = "ACTIVE") String status,
            @RequestParam(value = "limit", defaultValue = "20") int limit
    ) {
        return R.ok(rbacService.listUserOptions(keyword, ids, status, limit));
    }

    /**
     * 新增系统用户并绑定初始角色。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param req         新增用户请求体
     * @return 新创建的用户信息
     */
    @PostMapping("/users")
    public R<SystemRbacService.UserItem> createUser(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestBody CreateUserRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:user:create");
        return R.ok(rbacService.createUser(new SystemRbacService.CreateUserCommand(
                req.username(), req.password(), req.nickname(), req.email(), req.roleCodes(), req.assignments()
        )));
    }

    /**
     * 更新指定用户的基础信息、状态或重置密码。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param id          用户 ID
     * @param req         更新用户请求体
     * @return 空结果响应
     */
    @PutMapping("/users/{id}")
    public R<Void> updateUser(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id,
            @RequestBody UpdateUserRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:user:edit");
        rbacService.updateUser(id, new SystemRbacService.UpdateUserCommand(
                req.nickname(), req.email(), req.status(), req.newPassword()
        ));
        return R.ok(null);
    }

    /**
     * 全量替换指定用户的多组织任职绑定关系（用户-组织-角色三元关系）。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param id          用户 ID
     * @param req         多组织任职配置请求体
     * @return 更新后的任职详情列表
     */
    @PutMapping("/users/{id}/assignments")
    public R<List<SystemRbacService.UserAssignmentItem>> updateUserAssignments(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id,
            @RequestBody UpdateUserAssignmentsRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:user:edit");
        return R.ok(rbacService.updateUserAssignments(id, req.assignments()));
    }

    /**
     * 全量替换指定用户的角色绑定关系（兼容旧接口）。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @param id          用户 ID
     * @param req         角色编码列表请求体
     * @return 更新后的角色编码列表
     */
    @PutMapping("/users/{id}/roles")
    public R<List<String>> updateUserRoles(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id,
            @RequestBody UpdateUserRolesRequest req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:user:edit");
        return R.ok(rbacService.updateUserRoles(id, req.roleCodes()));
    }

    /**
     * 删除指定用户及其角色绑定关系。
     *
     * @param rolesHeader    当前用户角色列表请求头
     * @param operatorUserId 当前操作人用户 ID 请求头
     * @param id             待删除用户 ID
     * @return 空结果响应
     */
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

    /**
     * 查询系统全量权限字典列表。
     *
     * @param rolesHeader 当前用户角色列表请求头
     * @return 权限字典列表
     */
    @GetMapping("/permissions")
    public R<List<SystemRbacService.PermissionItem>> listPermissions(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:roles", "sys:role:manage", "sys:role:auth");
        return R.ok(rbacService.listPermissions());
    }
}
