package com.cudx.cloud.common.audit;

import java.util.Locale;

/**
 * 数据变更审计操作类型枚举。
 */
public enum AuditActionType {

    /** 新增操作。 */
    CREATE,

    /** 更新操作。 */
    UPDATE,

    /** 删除操作。 */
    DELETE;

    /**
     * 安全解析操作类型字符串，非法或为空时回退为 {@link #UPDATE}。
     *
     * @param raw 原始操作类型
     * @return 解析后的操作类型枚举
     */
    public static AuditActionType fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return UPDATE;
        }
        try {
            return AuditActionType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return UPDATE;
        }
    }
}
