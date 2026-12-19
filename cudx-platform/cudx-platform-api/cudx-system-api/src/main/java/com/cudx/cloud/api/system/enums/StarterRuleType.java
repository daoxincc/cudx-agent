package com.cudx.cloud.api.system.enums;

import java.util.Locale;

/**
 * 流程发起人关联参与者解析规则类型枚举（跨 {@code cudx-system-service} 与 {@code cudx-workflow-service} 共享）。
 */
public enum StarterRuleType {

    /** 发起人本人。 */
    SELF,

    /** 发起人直属部门负责人。 */
    DEPT_LEADER,

    /** 发起人上级部门负责人。 */
    UPPER_LEADER,

    /** 发起人所在部门全员。 */
    DEPT_MEMBERS;

    /**
     * 安全解析规则类型字符串，为空或非法时返回 {@link #SELF}。
     *
     * @param raw 原始规则类型字符串
     * @return 解析后的规则类型枚举
     */
    public static StarterRuleType parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return SELF;
        }
        try {
            return StarterRuleType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return SELF;
        }
    }
}
