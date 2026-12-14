package com.cudx.cloud.api.system.dto;

import java.util.List;
import java.util.UUID;

/**
 * 从 {@code cudx-system-service} 内部接口获取的用户认证凭据与激活组织权限快照。
 *
 * @param id            用户主键 ID
 * @param tenantId      租户标识
 * @param username      登录用户名
 * @param nickname      用户昵称
 * @param email         电子邮箱
 * @param passwordHash  密码哈希值
 * @param status        账号状态
 * @param isAdmin       当前激活组织下是否为管理员
 * @param activeOrgId   当前激活组织 ID
 * @param activeOrgCode 当前激活组织编码
 * @param activeOrgName 当前激活组织名称
 * @param dataScope     当前激活组织下的数据权限范围
 * @param allowedOrgIds 当前激活组织下允许访问的组织 ID 列表
 * @param roles         当前激活组织下的角色编码列表
 * @param permissions   当前激活组织下的权限码列表
 */
public record SystemUserAuthDTO(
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
) {
}
