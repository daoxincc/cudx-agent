package com.cudx.cloud.common.security;

import java.util.Locale;
import java.util.Optional;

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
     * 安全解析字符串为 {@link DataScopeType}，非法或为空时默认降级为 {@link #SELF}（仅用于读取存量数据，遵循最小权限原则）。
     *
     * @param value 数据范围字符串
     * @return 解析后的枚举值
     */
    public static DataScopeType fromString(String value) {
        return parseStrict(value).orElse(SELF);
    }

    /**
     * 严格解析字符串为 {@link DataScopeType}（支持首尾空白裁剪与大小写不敏感），用于配置写入接口输入校验。
     * <p>
     * 缺失、空白或未知值均返回 {@link Optional#empty()}，不静默降级为 {@link #SELF}。
     *
     * @param value 数据范围字符串
     * @return 合法枚举值，非法时返回空
     */
    public static Optional<DataScopeType> parseStrict(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(DataScopeType.valueOf(value.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
