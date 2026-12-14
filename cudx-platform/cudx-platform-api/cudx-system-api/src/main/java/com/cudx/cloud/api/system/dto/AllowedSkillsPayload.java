package com.cudx.cloud.api.system.dto;

import java.util.List;

/**
 * 角色可访问技能权限响应载荷。
 *
 * @param roles      解析后的角色编码列表
 * @param isAdmin    是否为管理员角色（拥有全部技能权限）
 * @param skillNames 允许访问的技能名称列表
 */
public record AllowedSkillsPayload(
        List<String> roles,
        boolean isAdmin,
        List<String> skillNames
) {
}
