package com.cudx.cloud.api.workflow.enums;

/**
 * 人工审批会签策略枚举。
 */
public enum ApprovalMode {
    /** 或签（或单人审批）：任意一人同意即通过 */
    ANY,
    /** 会签：全部审批人同意才通过，任一人驳回即驳回 */
    ALL,
    /** 依次审批：按审批人列表顺序依次流转 */
    SEQUENTIAL
}
