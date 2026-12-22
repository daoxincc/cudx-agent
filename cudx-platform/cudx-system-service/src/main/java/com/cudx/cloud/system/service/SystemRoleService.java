package com.cudx.cloud.system.service;

import java.util.List;
import java.util.UUID;

/**
 * 系统角色、功能权限授权、数据权限范围与 Agent 技能白名单服务接口。
 */
public interface SystemRoleService {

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
     * 查询默认租户下的所有角色及其权限和技能白名单。
     *
     * @return 角色列表
     */
    List<RoleItem> listRoles();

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
     * 校验指定角色编码在默认租户下是否存在，不存在时抛出非法参数异常。
     *
     * @param roleCode 规范化后的角色编码
     */
    void ensureRoleExists(String roleCode);

    /**
     * 校验非空并规范化单个角色编码为去空白大写形式。
     *
     * @param rawRoleCode 原始角色编码
     * @return 规范化后的角色编码
     */
    String normalizeRoleCode(String rawRoleCode);

    /**
     * 拆分逗号分隔的角色编码列表，执行去空白、转大写与保序去重处理。
     *
     * @param rawRoles 原始角色编码列表
     * @return 规范化且去重后的角色编码列表
     */
    List<String> normalizeRoles(List<String> rawRoles);
}
