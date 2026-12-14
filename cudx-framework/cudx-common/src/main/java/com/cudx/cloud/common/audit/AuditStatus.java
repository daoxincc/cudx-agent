package com.cudx.cloud.common.audit;

import java.util.Locale;

/**
 * 审计与任务执行结果状态枚举。
 */
public enum AuditStatus {

    /** 执行成功。 */
    SUCCESS,

    /** 执行失败。 */
    FAILED,

    /** 被安全护栏拦截。 */
    BLOCKED;

    /**
     * 安全解析执行状态字符串，为空或非法时默认返回 {@link #SUCCESS}。
     *
     * @param raw 原始状态字符串
     * @return 解析后的状态枚举
     */
    public static AuditStatus fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return SUCCESS;
        }
        try {
            return AuditStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return SUCCESS;
        }
    }
}
