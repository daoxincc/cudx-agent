package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流受控外部动作本地业务回写状态枚举。
 */
public enum ControlledActionWritebackStatus {
    /** 待执行本地业务回写 */
    PENDING,
    /** 本地业务回写已完成 */
    DONE,
    /** 本地业务回写重试耗尽失败 */
    FAILED
}
