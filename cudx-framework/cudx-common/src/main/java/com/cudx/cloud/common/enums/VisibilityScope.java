package com.cudx.cloud.common.enums;

import java.util.Locale;

/**
 * 通用资源可见性范围枚举（适用于 Agent 应用、知识库等支持多级共享的业务资产）。
 */
public enum VisibilityScope {

    /** 仅创建人私有可见。 */
    PRIVATE,

    /** 所属组织范围内可见。 */
    ORG,

    /** 当前租户内全员可见。 */
    TENANT;

    /**
     * 判断给定可见性字符串是否匹配当前枚举（大小写不敏感）。
     *
     * @param raw 原始可见性字符串
     * @return 匹配返回 {@code true}
     */
    public boolean matches(String raw) {
        return raw != null && this.name().equalsIgnoreCase(raw.trim());
    }

    /**
     * 安全解析可见性字符串：为空或非法时返回指定的默认范围。
     *
     * @param raw          原始可见性字符串
     * @param defaultScope 默认可见性范围
     * @return 解析后的可见性枚举
     */
    public static VisibilityScope parseOrDefault(String raw, VisibilityScope defaultScope) {
        if (raw == null || raw.isBlank()) {
            return defaultScope;
        }
        try {
            return VisibilityScope.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return defaultScope;
        }
    }
}
