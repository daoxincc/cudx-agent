package com.cudx.cloud.system.service;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.system.dto.UserPageQuery;

import java.util.List;
import java.util.UUID;

/**
 * 系统管理服务 RBAC 业务接口：用户、角色、动态菜单/按钮权限树、技能白名单与登录认证。
 */
public interface SystemRbacService {

    /**
     * 动态菜单与按钮权限树节点。
     *
     * @param id         权限节点主键 ID
     * @param permCode   权限编码
     * @param permName   菜单或按钮名称
     * @param permType   节点类型（DIR/MENU/BUTTON）
     * @param parentCode 父级权限编码
     * @param routePath  前端路由路径
     * @param component  前端组件名称
     * @param icon       菜单图标名称
     * @param visible    是否在侧边栏可见
     * @param status     状态（ACTIVE/DISABLED）
     * @param sortOrder  排序号
     * @param buttons    当前菜单下已授权的按钮权限编码列表
     * @param children   子节点列表
     */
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

    /**
     * 当前登录用户完整画像信息。
     *
     * @param id            用户主键 ID
     * @param username      登录用户名
     * @param nickname      用户昵称
     * @param email         电子邮箱
     * @param status        账号状态
     * @param isAdmin       是否拥有管理员角色
     * @param roles         已绑定角色编码列表
     * @param permissions   已授权功能权限编码列表
     * @param allowedSkills 已授权 Agent 技能名称列表
     * @param menus         已授权动态菜单树
     */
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

    /**
     * 登录与会话刷新结果。
     *
     * @param accessToken 签发的 JWT 访问令牌
     * @param expiresIn   令牌有效期（秒）
     * @param user        当前用户画像
     */
    record LoginResult(
            String accessToken,
            long expiresIn,
            UserProfile user
    ) {}

    /**
     * 仅供内部认证服务（{@code cudx-auth-service}）使用的用户认证凭据与权限快照。
     *
     * @param id           用户主键 ID
     * @param tenantId     租户标识
     * @param username     登录用户名
     * @param nickname     用户昵称
     * @param email        电子邮箱
     * @param passwordHash 密码哈希值
     * @param status       账号状态（ACTIVE/DISABLED）
     * @param isAdmin      是否为管理员
     * @param roles        角色编码列表
     * @param permissions  功能权限码列表
     */
    record UserAuthDetails(
            UUID id,
            String tenantId,
            String username,
            String nickname,
            String email,
            String passwordHash,
            String status,
            boolean isAdmin,
            List<String> roles,
            List<String> permissions
    ) {}

    /**
     * 按用户名查询用户认证凭据与角色权限快照（供 {@code cudx-auth-service} 内部调用）。
     *
     * @param username 登录用户名
     * @return 用户认证详情，用户不存在时抛出 404
     */
    UserAuthDetails loadUserAuthByUsername(String username);

    /**
     * 用户列表展示项。
     *
     * @param id        用户主键 ID
     * @param username  登录用户名
     * @param nickname  用户昵称
     * @param email     电子邮箱
     * @param status    账号状态
     * @param roleCodes 已绑定角色编码列表
     * @param createdAt 创建时间字符串
     */
    record UserItem(
            UUID id,
            String username,
            String nickname,
            String email,
            String status,
            List<String> roleCodes,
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
     * 权限字典条目。
     *
     * @param id         权限主键 ID
     * @param permCode   权限编码
     * @param permName   权限名称
     * @param permType   权限类型（DIR/MENU/BUTTON）
     * @param parentCode 父级权限编码
     * @param sortOrder  排序号
     */
    record PermissionItem(
            UUID id,
            String permCode,
            String permName,
            String permType,
            String parentCode,
            int sortOrder
    ) {}

    /**
     * 角色详情展示项。
     *
     * @param id          角色主键 ID
     * @param roleCode    角色编码
     * @param roleName    角色名称
     * @param description 角色描述
     * @param isAdmin     是否为管理员角色
     * @param permCodes   已授权权限编码列表
     * @param skillNames  已授权 Agent 技能名称列表
     */
    record RoleItem(
            UUID id,
            String roleCode,
            String roleName,
            String description,
            boolean isAdmin,
            List<String> permCodes,
            List<String> skillNames
    ) {}

    /**
     * 运行期角色技能白名单解析结果。
     *
     * @param roles      规范化后的角色编码列表
     * @param isAdmin    是否包含管理员角色
     * @param skillNames 允许使用的技能名称去重列表
     */
    record AllowedSkillsResult(
            List<String> roles,
            boolean isAdmin,
            List<String> skillNames
    ) {}

    /**
     * 校验用户凭据并生成登录会话与 JWT 令牌。
     *
     * @param username 登录用户名
     * @param password 登录明文密码
     * @return 登录结果
     */
    LoginResult login(String username, String password);

    /**
     * 按用户 ID 加载并组装当前用户完整画像。
     *
     * @param userIdStr 用户 ID 字符串
     * @return 用户画像
     */
    UserProfile getUserProfile(String userIdStr);

    /**
     * 刷新指定用户会话，基于最新角色与权限重新签发 JWT 令牌。
     *
     * @param userIdStr 用户 ID 字符串
     * @return 包含最新令牌与用户画像的登录结果
     */
    LoginResult refreshSession(String userIdStr);

    /**
     * 校验原密码后更新当前用户密码。
     *
     * @param userIdStr   用户 ID 字符串
     * @param oldPassword 原密码
     * @param newPassword 新密码
     */
    void changePassword(String userIdStr, String oldPassword, String newPassword);

    /**
     * 新增用户命令参数。
     *
     * @param username  登录用户名
     * @param password  初始密码
     * @param nickname  用户昵称
     * @param email     电子邮箱
     * @param roleCodes 初始绑定的角色编码列表
     */
    record CreateUserCommand(
            String username,
            String password,
            String nickname,
            String email,
            List<String> roleCodes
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
     * 新增或更新菜单权限节点的命令参数。
     *
     * @param permCode   权限编码
     * @param permName   菜单或按钮名称
     * @param permType   权限类型（DIR/MENU/BUTTON）
     * @param parentCode 父级权限编码
     * @param routePath  前端路由路径
     * @param component  前端组件名称
     * @param icon       图标名称
     * @param visible    是否可见
     * @param status     状态（ACTIVE/DISABLED）
     * @param sortOrder  排序号
     */
    record SaveMenuCommand(
            String permCode,
            String permName,
            String permType,
            String parentCode,
            String routePath,
            String component,
            String icon,
            boolean visible,
            String status,
            int sortOrder
    ) {}

    /**
     * 查询默认租户下的全量用户列表。
     *
     * @return 用户列表
     */
    List<UserItem> listUsers();

    /**
     * 按关键字、状态与角色条件分页查询用户列表。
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
     * 创建新用户、绑定初始角色并同步用户名称缓存与审计日志。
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
     * 全量替换指定用户绑定的角色集合。
     *
     * @param userId    用户 ID
     * @param roleCodes 目标角色编码列表
     * @return 规范化后生效的角色编码列表
     */
    List<String> updateUserRoles(UUID userId, List<String> roleCodes);

    /**
     * 删除指定用户及其角色绑定并清理名称缓存。
     *
     * @param userId         待删除用户 ID
     * @param operatorUserId 当前操作人用户 ID（用于防止自删）
     */
    void deleteUser(UUID userId, String operatorUserId);

    /**
     * 查询系统全量权限字典条目列表。
     *
     * @return 权限字典列表
     */
    List<PermissionItem> listPermissions();

    /**
     * 查询包含目录、菜单与按钮的完整权限树。
     *
     * @return 完整菜单权限树
     */
    List<MenuTreeNode> listFullMenuTree();

    /**
     * 根据已授予权限集合构建当前用户可见的动态菜单树（含各菜单下按钮编码）。
     *
     * @param grantedPermissions 已授予权限编码列表
     * @param isAdmin            是否为管理员角色
     * @return 已授权动态菜单树
     */
    List<MenuTreeNode> resolveAuthorizedMenuTree(List<String> grantedPermissions, boolean isAdmin);

    /**
     * 新增菜单或按钮权限节点，并自动授予内置 ADMIN 角色。
     *
     * @param cmd 保存菜单命令
     * @return 新创建的菜单树节点
     */
    MenuTreeNode createMenu(SaveMenuCommand cmd);

    /**
     * 更新指定菜单或按钮权限节点信息。
     *
     * @param id  权限节点 ID
     * @param cmd 保存菜单命令
     * @return 更新后的菜单树节点
     */
    MenuTreeNode updateMenu(UUID id, SaveMenuCommand cmd);

    /**
     * 级联删除指定菜单权限节点及其全部子节点和角色授权关联。
     *
     * @param id 权限节点 ID
     */
    void deleteMenu(UUID id);

    /**
     * 查询默认租户下的所有角色及其权限和技能白名单。
     *
     * @return 角色列表
     */
    List<RoleItem> listRoles();

    /**
     * 创建新角色并授予默认对话菜单权限。
     *
     * @param rawRoleCode 原始角色编码
     * @param roleName    角色名称
     * @param description 角色描述
     * @return 新创建的角色信息
     */
    RoleItem createRole(String rawRoleCode, String roleName, String description);

    /**
     * 全量替换指定角色绑定的功能权限集合。
     *
     * @param rawRoleCode 原始角色编码
     * @param permCodes   目标权限编码列表
     * @return 生效的权限编码列表
     */
    List<String> updateRolePermissions(String rawRoleCode, List<String> permCodes);

    /**
     * 全量替换指定角色可使用的 Agent 技能白名单。
     *
     * @param rawRoleCode 原始角色编码
     * @param skillNames  目标技能名称列表
     * @param operator    操作人用户名
     * @return 生效的技能名称列表
     */
    List<String> updateRoleSkills(String rawRoleCode, List<String> skillNames, String operator);

    /**
     * 删除指定角色及其关联的用户、权限与技能授权数据。
     *
     * @param rawRoleCode 原始角色编码
     */
    void deleteRole(String rawRoleCode);

    /**
     * 解析指定角色集合允许使用的 Agent 技能白名单及管理员标识。
     *
     * @param rawRoles 原始角色编码列表
     * @return 技能白名单解析结果
     */
    AllowedSkillsResult resolveAllowedSkills(List<String> rawRoles);

    /**
     * 解析指定角色集合拥有的去重权限编码列表。
     *
     * @param rawRoles 原始角色编码列表
     * @return 权限编码列表
     */
    List<String> resolvePermissionsForRoles(List<String> rawRoles);

    /**
     * 实时校验请求头中角色是否具备任一所需权限，不满足时抛出 403 异常。
     *
     * @param rolesHeader         逗号分隔的角色编码请求头
     * @param requiredPermissions 允许放行的候选权限编码集合
     */
    void requireAdminOrPermission(String rolesHeader, String... requiredPermissions);
}
