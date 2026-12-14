package com.cudx.cloud.common.security;

import java.util.Locale;

/**
 * 角色数据权限范围枚举（基于当前激活组织生效）。
 */
public enum DataScopeType {

    /** 全部数据权限（本租户内不限组织）。 */
    ALL(1),

    /** 本组织及所有下级组织数据权限。 */
    ORG_AND_CHILD(2),

    /** 自定义组织集合数据权限（取 {@code sys_role_org_scope} 配置）。 */
    CUSTOM(3),

    /** 仅本组织数据权限。 */
    ORG(4),

    /** 仅本人创建/归属数据权限。 */
    SELF(5);

    private final int priority;

    DataScopeType(int priority) {
        this.priority = priority;
    }

    /**
     * 获取权限范围优先级（数值越小权限范围越大）。
     *
     * @return 优先级序号
     */
    public int getPriority() {
        return priority;
    }

    /**
     * 安全解析字符串为 {@link DataScopeType}，非法或为空时默认降级为 {@link #SELF}（最小权限原则）。
     *
     * @param value 数据范围字符串
     * @return 解析后的枚举值
     */
    public static DataScopeType fromString(String value) {
        if (value == null || value.isBlank()) {
            return SELF;
        }
        try {
            return DataScopeType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return SELF;
        }
    }
}
