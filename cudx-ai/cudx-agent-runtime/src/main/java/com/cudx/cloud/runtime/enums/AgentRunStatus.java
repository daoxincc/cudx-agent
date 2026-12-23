package com.cudx.cloud.runtime.enums;

/**
 * Agent 运行任务生命周期状态枚举。
 */
public enum AgentRunStatus {

    /** 正在运行中。 */
    RUNNING,

    /** 命中高风险工具挂起等待人工审批（HITL）。 */
    WAITING_APPROVAL,

    /** 已正常完成。 */
    DONE,

    /** 已被用户主动中止。 */
    CANCELLED,

    /** 因模型超时、服务重启或异常终止。 */
    ERROR;

    /**
     * 判断当前状态是否为终态。
     *
     * @return 终态返回 {@code true}
     */
    public boolean isTerminal() {
        return this == DONE || this == CANCELLED || this == ERROR;
    }
}
