package com.cudx.cloud.common.enums;

import java.util.Locale;

/**
 * 通用启用/禁用状态枚举（适用于用户、组织、菜单、任职关系、记忆条目等基础主数据）。
 */
public enum EnableStatus {

    /** 启用 / 正常状态。 */
    ACTIVE,

    /** 禁用 / 停用状态。 */
    DISABLED;

    /** 启用状态编码常量（用于注解默认值等编译期常量场景）。 */
    public static final String ACTIVE_CODE = "ACTIVE";

    /** 禁用状态编码常量（用于注解默认值等编译期常量场景）。 */
    public static final String DISABLED_CODE = "DISABLED";

    /**
     * 判断给定状态字符串是否为启用状态（大小写不敏感）。
     *
     * @param status 状态字符串
     * @return 为 {@code ACTIVE} 返回 {@code true}
     */
    public static boolean isActive(String status) {
        return status != null && ACTIVE.name().equalsIgnoreCase(status.trim());
    }

    /**
     * 规范化状态字符串：为空时默认返回 {@link #ACTIVE}，非法值抛出 {@link IllegalArgumentException}。
     *
     * @param raw 原始状态字符串
     * @return 解析后的状态枚举
     */
    public static EnableStatus parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return ACTIVE;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return EnableStatus.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("非法状态: " + raw);
        }
    }
}
