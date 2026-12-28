package com.cudx.cloud.system.service;

import com.cudx.cloud.common.security.AuthScopeSnapshot;

import java.util.List;
import java.util.UUID;

/**
 * 系统认证、用户会话、激活组织切换与完整用户画像服务接口。
 */
public interface SystemAuthService {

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
            List<SystemMenuService.MenuTreeNode> menus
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
     * 校验用户凭据并生成登录会话与 JWT 令牌。
     *
     * @param username 登录用户名
     * @param password 登录明文密码
     * @return 登录结果
     */
    LoginResult login(String username, String password);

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
     * @param targetOrgId 目标激活组织 ID（为空时优先恢复上次激活组织，其次回退首个有效组织）
     * @param strict      是否严格校验目标组织存在有效任职
     * @return 目标激活组织下的认证详情与权限快照
     */
    UserAuthDetails loadUserAuthByUserIdAndOrg(UUID userId, UUID targetOrgId, boolean strict);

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
     * 按租户、用户 ID 与目标激活组织实时计算并缓存最新权威权限快照（供网关秒级同步权限变更与拦截失效会话）。
     *
     * @param tenantId    租户标识
     * @param userId      用户主键 ID
     * @param activeOrgId 当前会话绑定的激活组织 ID（可为空）
     * @return 最新动态权限快照
     */
    AuthScopeSnapshot resolveAuthScopeSnapshot(String tenantId, UUID userId, UUID activeOrgId);

    /**
     * 校验原密码后更新当前用户密码。
     *
     * @param userIdStr   用户 ID 字符串
     * @param oldPassword 原密码
     * @param newPassword 新密码
     */
    void changePassword(String userIdStr, String oldPassword, String newPassword);
}
