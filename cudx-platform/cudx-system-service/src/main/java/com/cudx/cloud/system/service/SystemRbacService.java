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
     * @param linkType   链接类型（INTERNAL/IFRAME/EXTERNAL）
     * @param linkUrl    外链地址（http/https）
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
            String linkType,
            String linkUrl,
            String icon,
            boolean visible,
            String status,
            int sortOrder,
            List<String> buttons,
            List<MenuTreeNode> children
    ) {}

    /**
     * 用户在某个组织下的任职身份摘要（用于顶栏组织/身份切换器展示）。
     *
     * @param orgId         组织主键 ID
     * @param orgCode       组织编码
     * @param orgName       组织名称
     * @param positionTitle 岗位/头衔
     * @param primary       是否为主组织
     * @param roles         在该组织下拥有的角色编码列表
     */
    record OrgIdentitySummary(
            UUID orgId,
            String orgCode,
            String orgName,
            String positionTitle,
            boolean primary,
            List<String> roles
    ) {}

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
     * 当前登录用户完整画像信息（严格基于当前激活组织计算角色、功能权限、技能与数据范围）。
     *
     * @param id            用户主键 ID
     * @param username      登录用户名
     * @param nickname      用户昵称
     * @param email         电子邮箱
     * @param status        账号状态
     * @param isAdmin       当前激活组织下是否拥有管理员角色
     * @param activeOrgId   当前激活组织 ID
     * @param activeOrgCode 当前激活组织编码
     * @param activeOrgName 当前激活组织名称
     * @param dataScope     当前激活组织下生效的数据权限范围
     * @param allowedOrgIds 当前激活组织下允许访问的组织 ID 列表
     * @param availableOrgs 用户所有可切换的有效任职组织列表
     * @param roles         当前激活组织下已绑定角色编码列表
     * @param permissions   当前激活组织下已授权功能权限编码列表
     * @param allowedSkills 当前激活组织下已授权 Agent 技能名称列表
     * @param menus         当前激活组织下已授权动态菜单树
     */
    record UserProfile(
            UUID id,
            String username,
            String nickname,
            String email,
            String status,
            boolean isAdmin,
            UUID activeOrgId,
            String activeOrgCode,
            String activeOrgName,
            String dataScope,
            List<UUID> allowedOrgIds,
            List<OrgIdentitySummary> availableOrgs,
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
     * 仅供内部认证服务（{@code cudx-auth-service}）使用的用户认证凭据与激活组织权限快照。
     *
     * @param id            用户主键 ID
     * @param tenantId      租户标识
     * @param username      登录用户名
     * @param nickname      用户昵称
     * @param email         电子邮箱
     * @param passwordHash  密码哈希值
     * @param status        账号状态（ACTIVE/DISABLED）
     * @param isAdmin       当前激活组织下是否为管理员
     * @param activeOrgId   当前激活组织 ID
     * @param activeOrgCode 当前激活组织编码
     * @param activeOrgName 当前激活组织名称
     * @param dataScope     当前激活组织下的数据权限范围
     * @param allowedOrgIds 当前激活组织下允许访问的组织 ID 列表
     * @param roles         当前激活组织下的角色编码列表
     * @param permissions   当前激活组织下的功能权限码列表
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
            UUID activeOrgId,
            String activeOrgCode,
            String activeOrgName,
            String dataScope,
            List<UUID> allowedOrgIds,
            List<String> roles,
            List<String> permissions
    ) {}

    /**
     * 按用户名查询用户认证凭据与默认主组织权限快照（供 {@code cudx-auth-service} 登录调用）。
     *
     * @param username 登录用户名
     * @return 用户认证详情，用户不存在时抛出 404
     */
    UserAuthDetails loadUserAuthByUsername(String username);

    /**
     * 按用户 ID 与指定目标组织校验任职并加载权限快照（供 {@code cudx-auth-service} 组织切换与续期调用）。
     *
     * @param userId      用户主键 ID
     * @param targetOrgId 目标激活组织 ID（为空时回退主组织）
     * @return 目标激活组织下的认证详情与权限快照
     */
    UserAuthDetails loadUserAuthByUserIdAndOrg(UUID userId, UUID targetOrgId, boolean strict);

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
     * @param id           角色主键 ID
     * @param roleCode     角色编码
     * @param roleName     角色名称
     * @param description  角色描述
     * @param isAdmin      是否为管理员角色
     * @param dataScope    数据权限范围（ALL/ORG_AND_CHILD/CUSTOM/ORG/SELF）
     * @param customOrgIds 自定义数据权限组织 ID 列表
     * @param permCodes    已授权权限编码列表
     * @param skillNames   已授权 Agent 技能名称列表
     */
    record RoleItem(
            UUID id,
            String roleCode,
            String roleName,
            String description,
            boolean isAdmin,
            String dataScope,
            List<UUID> customOrgIds,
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
     * 按用户 ID 加载并组装当前用户完整画像（默认激活主组织）。
     *
     * @param userIdStr 用户 ID 字符串
     * @return 用户画像
     */
    UserProfile getUserProfile(String userIdStr);

    /**
     * 按用户 ID 与指定激活组织 ID 加载并组装当前用户完整画像。
     *
     * @param userIdStr   用户 ID 字符串
     * @param activeOrgId 当前激活组织 ID（为空时回退主组织）
     * @return 用户画像
     */
    UserProfile getUserProfile(String userIdStr, UUID activeOrgId);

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
     * 新增或更新菜单权限节点的命令参数。
     *
     * @param permCode   权限编码
     * @param permName   菜单或按钮名称
     * @param permType   权限类型（DIR/MENU/BUTTON）
     * @param parentCode 父级权限编码
     * @param routePath  前端路由路径
     * @param component  前端组件名称
     * @param linkType   链接类型（INTERNAL/IFRAME/EXTERNAL）
     * @param linkUrl    外链地址（http/https）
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
            String linkType,
            String linkUrl,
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
     * 查询指定租户下全部启用状态用户的 ID 字符串列表（供内部微服务全员通知展开使用）。
     *
     * @param tenantId 租户 ID（为空时默认使用 default）
     * @return 启用状态用户 ID 列表
     */
    List<String> listActiveUserIds(String tenantId);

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
     * 新增角色命令参数。
     *
     * @param roleCode     原始角色编码
     * @param roleName     角色名称
     * @param description  角色描述
     * @param dataScope    数据权限范围（为空默认 {@code ORG_AND_CHILD}）
     * @param customOrgIds 自定义数据权限组织 ID 列表
     */
    record CreateRoleCommand(
            String roleCode,
            String roleName,
            String description,
            String dataScope,
            List<UUID> customOrgIds
    ) {}

    /**
     * 创建新角色并授予默认对话菜单权限。
     *
     * @param cmd 新增角色命令
     * @return 新创建的角色信息
     */
    RoleItem createRole(CreateRoleCommand cmd);

    /**
     * 更新指定角色的数据权限范围及自定义组织集合。
     *
     * @param rawRoleCode  原始角色编码
     * @param dataScope    目标数据权限范围
     * @param customOrgIds 自定义组织 ID 列表（仅 {@code CUSTOM} 时保存）
     * @return 更新后的角色信息
     */
    RoleItem updateRoleDataScope(String rawRoleCode, String dataScope, List<UUID> customOrgIds);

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
