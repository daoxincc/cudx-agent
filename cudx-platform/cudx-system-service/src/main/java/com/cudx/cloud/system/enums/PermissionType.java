package com.cudx.cloud.system.enums;

import com.cudx.cloud.common.exception.BusinessException;

import java.util.Locale;

/**
 * 菜单与按钮权限节点类型枚举。
 */
public enum PermissionType {

    /** 导航目录。 */
    DIR,

    /** 路由菜单页面。 */
    MENU,

    /** 页面内操作按钮。 */
    BUTTON;

    /**
     * 判断给定类型字符串是否为按钮节点（大小写不敏感）。
     *
     * @param raw 原始类型字符串
     * @return 为 {@code BUTTON} 返回 {@code true}
     */
    public static boolean isButton(String raw) {
        return raw != null && BUTTON.name().equalsIgnoreCase(raw.trim());
    }

    /**
     * 规范化权限节点类型：为空默认 {@link #MENU}，非法值抛出 {@link IllegalArgumentException}。
     *
     * @param raw 原始类型字符串
     * @return 解析后的节点类型枚举
     */
    public static PermissionType parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return MENU;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return PermissionType.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            // 仅支持 DIR（目录）、MENU（菜单）、BUTTON（按钮）类型
            throw BusinessException.of(SystemErrorCode.MENU_PERM_TYPE_INVALID);
        }
    }
}
