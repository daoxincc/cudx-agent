package com.cudx.cloud.system.service;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.system.dto.UserPageQuery;

import java.util.List;
import java.util.UUID;

/**
 * 系统用户与多组织任职管理服务接口。
 */
public interface SystemUserService {

    /**
     * 用户-组织-角色任职详情展示项。
     *
     * @param id            任职主键 ID
     * @param orgId         组织主键 ID
     * @param orgCode       组织编码
     * @param orgName       组织名称
     * @param roleCode      角色编码
     * @param roleName      角色名称
     * @param positionTitle 岗位/头衔
     * @param primary       是否为主组织任职
     * @param status        任职状态（ACTIVE/DISABLED）
     */
    record UserAssignmentItem(
            UUID id,
            UUID orgId,
            String orgCode,
            String orgName,
            String roleCode,
            String roleName,
            String positionTitle,
            boolean primary,
            String status
    ) {}

    /**
     * 保存用户任职命令参数。
     *
     * @param orgId         组织主键 ID
     * @param roleCode      角色编码
     * @param positionTitle 岗位/头衔（可选）
     * @param primary       是否为主组织任职
     */
    record UserAssignmentCommand(
            UUID orgId,
            String roleCode,
            String positionTitle,
            boolean primary
    ) {}

    /**
     * 用户列表展示项。
     *
     * @param id          用户主键 ID
     * @param username    登录用户名
     * @param nickname    用户昵称
     * @param email       电子邮箱
     * @param status      账号状态
     * @param roleCodes   已绑定角色编码去重列表
     * @param assignments 用户多组织任职列表
     * @param createdAt   创建时间字符串
     */
    record UserItem(
            UUID id,
            String username,
            String nickname,
            String email,
            String status,
            List<String> roleCodes,
            List<UserAssignmentItem> assignments,
            String createdAt
    ) {}

    /**
     * 通用选人下拉选项（脱敏精简视图）。
     *
     * @param id       用户主键 ID
     * @param username 登录用户名
     * @param nickname 用户昵称
     * @param status   账号状态
     */
    record UserOption(
            UUID id,
            String username,
            String nickname,
            String status
    ) {}

    /**
     * 新增用户命令参数。
     *
     * @param username    登录用户名
     * @param password    初始密码
     * @param nickname    用户昵称
     * @param email       电子邮箱
     * @param roleCodes   兼容旧版：仅传角色编码时默认挂载到当前操作人的激活组织
     * @param assignments 推荐新版：多组织任职配置列表
     */
    record CreateUserCommand(
            String username,
            String password,
            String nickname,
            String email,
            List<String> roleCodes,
            List<UserAssignmentCommand> assignments
    ) {}

    /**
     * 更新用户基础信息命令参数。
     *
     * @param nickname    用户昵称
     * @param email       电子邮箱
     * @param status      账号状态
     * @param newPassword 重置密码（可选）
     */
    record UpdateUserCommand(
            String nickname,
            String email,
            String status,
            String newPassword
    ) {}

    /**
     * 查询默认租户下的全量用户列表。
     *
     * @return 用户列表
     */
    List<UserItem> listUsers();

    /**
     * 按关键字、状态、角色与组织条件分页查询用户列表。
     *
     * @param query 分页与筛选参数
     * @return 用户分页结果
     */
    PageResult<UserItem> pageUsers(UserPageQuery query);

    /**
     * 查询脱敏用户下拉选项，支持关键字检索与按 ID 列表回显。
     *
     * @param keyword 模糊检索关键字
     * @param ids     指定回显的用户 ID 集合
     * @param status  账号状态筛选条件
     * @param limit   返回条数上限
     * @return 脱敏用户下拉选项列表
     */
    List<UserOption> listUserOptions(String keyword, List<UUID> ids, String status, int limit);

    /**
     * 查询指定租户下全部启用状态用户的 ID 字符串列表（供内部微服务全员通知展开使用）。
     *
     * @param tenantId 租户 ID（为空时默认使用 default）
     * @return 启用状态用户 ID 列表
     */
    List<String> listActiveUserIds(String tenantId);

    /**
     * 创建新用户、绑定初始组织任职并同步用户名称缓存与审计日志。
     *
     * @param cmd 新增用户命令
     * @return 新创建的用户展示项
     */
    UserItem createUser(CreateUserCommand cmd);

    /**
     * 更新指定用户的基础信息、状态或密码，并同步缓存与审计日志。
     *
     * @param userId 用户 ID
     * @param cmd    更新用户命令
     */
    void updateUser(UUID userId, UpdateUserCommand cmd);

    /**
     * 全量替换指定用户绑定的角色集合（兼容旧接口：挂载至用户主组织或当前激活组织）。
     *
     * @param userId    用户 ID
     * @param roleCodes 目标角色编码列表
     * @return 规范化后生效的角色编码列表
     */
    List<String> updateUserRoles(UUID userId, List<String> roleCodes);

    /**
     * 全量替换指定用户的多组织任职配置（用户-组织-角色三元关系）。
     *
     * @param userId      用户 ID
     * @param assignments 目标任职配置列表
     * @return 生效的任职展示项列表
     */
    List<UserAssignmentItem> updateUserAssignments(UUID userId, List<UserAssignmentCommand> assignments);

    /**
     * 删除指定用户及其任职绑定并清理名称缓存。
     *
     * @param userId         待删除用户 ID
     * @param operatorUserId 当前操作人用户 ID（用于防止自删）
     */
    void deleteUser(UUID userId, String operatorUserId);
}
