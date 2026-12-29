package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流受控外部写动作生命周期状态枚举（Wave 1 G1/G2）。
 */
public enum ControlledActionStatus {
    /** 已绑定审批待办，等待人工审批 */
    PENDING_APPROVAL,
    /** 审批已通过，待执行前复核与认领 */
    APPROVED,
    /** 审批拒绝或外部明确业务拒绝 */
    REJECTED,
    /** 流程终止取消（尚未发往外部的待审批/已审批动作） */
    CANCELLED,
    /** 审批超时失效 */
    EXPIRED,
    /** 执行前权限或对象版本复核不通过 */
    PRECHECK_FAILED,
    /** 已原子认领执行权，正在调用外部系统 */
    EXECUTING,
    /** 外部系统已受理，等待最终结果确认或回调 */
    ACCEPTED,
    /** 外部系统已确认生效 */
    CONFIRMED,
    /** 传输超时且核对无法确认，已暂停自动重试并移交对账人 */
    RESULT_UNKNOWN,
    /** 经对账人人工核查裁决为外部已生效 */
    RECONCILED_CONFIRMED,
    /** 经对账人人工核查裁决为外部未生效 */
    RECONCILED_FAILED;

    /**
     * 判断当前状态是否为不可逆终态（防止晚到回调或旧执行者覆盖）。
     *
     * @return 若为终态返回 {@code true}
     */
    public boolean isTerminal() {
        return this == CONFIRMED
                || this == REJECTED
                || this == CANCELLED
                || this == EXPIRED
                || this == PRECHECK_FAILED
                || this == RECONCILED_CONFIRMED
                || this == RECONCILED_FAILED;
    }

    /**
     * 判断当前状态是否代表外部动作已确认生效（可推进本地回写与流程续跑）。
     *
     * @return 若已确认生效返回 {@code true}
     */
    public boolean isConfirmedEffective() {
        return this == CONFIRMED || this == RECONCILED_CONFIRMED;
    }
}
