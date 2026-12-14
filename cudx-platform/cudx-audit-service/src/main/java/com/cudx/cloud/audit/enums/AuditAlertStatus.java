package com.cudx.cloud.audit.enums;

import java.util.Locale;

/**
 * 审计异常告警处置状态枚举。
 */
public enum AuditAlertStatus {

    /** 待处理告警。 */
    OPEN,

    /** 已确认已知晓。 */
    ACKNOWLEDGED,

    /** 已解决闭环。 */
    RESOLVED,

    /** 已忽略。 */
    IGNORED;

    /**
     * 判断给定状态是否为合法的告警处置目标状态（仅允许 {@code ACKNOWLEDGED}、{@code RESOLVED}、{@code IGNORED}）。
     *
     * @param raw 原始状态字符串
     * @return 合法处置状态返回 {@code true}
     */
    public static boolean isValidHandleTarget(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            AuditAlertStatus status = AuditAlertStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            return status == ACKNOWLEDGED || status == RESOLVED || status == IGNORED;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
