package com.cudx.cloud.workflow.enums;

import java.util.Locale;

/**
 * 人工审批任务超时处理动作枚举。
 */
public enum TaskTimeoutAction {
    /** 超时仅发送催办提醒，不自动结束审批 */
    REMIND,
    /** 超时自动通过审批（受控外部写动作节点禁止使用） */
    AUTO_APPROVE,
    /** 超时自动驳回并失效任务 */
    AUTO_REJECT;

    /**
     * 安全解析超时处理动作，空值或非法值默认回退为 {@link #REMIND}。
     *
     * @param raw 原始配置值
     * @return 解析后的超时动作枚举
     */
    public static TaskTimeoutAction parseOrDefault(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return REMIND;
        }
        try {
            return TaskTimeoutAction.valueOf(String.valueOf(raw).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return REMIND;
        }
    }
}
