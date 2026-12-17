package com.cudx.cloud.api.workflow.enums;

import java.util.Locale;

/**
 * 审批节点驳回退回策略枚举。
 */
public enum RejectStrategy {

    /** 固定驳回至上一级执行节点。 */
    PREVIOUS,

    /** 固定驳回至发起人起始节点。 */
    START,

    /** 固定驳回至配置的上游指定节点。 */
    SPECIFIC,

    /** 由审批人从允许的上游节点范围内自选驳回目标。 */
    USER_SELECT;

    /**
     * 安全解析驳回策略，为空或非法时默认返回 {@link #USER_SELECT}。
     *
     * @param raw 原始策略值
     * @return 解析后的驳回策略枚举
     */
    public static RejectStrategy parseOrDefault(Object raw) {
        if (raw == null) {
            return USER_SELECT;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return USER_SELECT;
        }
        String upper = text.toUpperCase(Locale.ROOT);
        for (RejectStrategy item : values()) {
            if (item.name().equals(upper)) {
                return item;
            }
        }
        return USER_SELECT;
    }
}
