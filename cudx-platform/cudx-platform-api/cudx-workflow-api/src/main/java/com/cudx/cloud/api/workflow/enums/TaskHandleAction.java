package com.cudx.cloud.api.workflow.enums;

/**
 * 人工审批任务办理动作枚举。
 */
public enum TaskHandleAction {

    /** 审批同意（或发起人退回后重新提交）。 */
    APPROVE,

    /** 审批驳回。 */
    REJECT
}
