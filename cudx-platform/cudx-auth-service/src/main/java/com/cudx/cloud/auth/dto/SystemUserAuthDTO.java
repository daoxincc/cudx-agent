package com.cudx.cloud.auth.dto;

import java.util.List;
import java.util.UUID;

/**
 * 从 {@code cudx-system-service} 内部接口获取的用户认证凭据与权限快照。
 *
 * @param id           用户主键 ID
 * @param tenantId     租户标识
 * @param username     登录用户名
 * @param nickname     用户昵称
 * @param email        电子邮箱
 * @param passwordHash 密码哈希值
 * @param status       账号状态
 * @param isAdmin      是否为管理员
 * @param roles        角色编码列表
 * @param permissions  权限码列表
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
        List<String> roles,
        List<String> permissions
) {
}
