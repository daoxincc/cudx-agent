package com.cudx.cloud.audit.enums;

/**
 * 审计冷热分离归档执行状态枚举。
 */
public enum AuditArchiveStatus {

    /** 归档成功。 */
    SUCCESS,

    /** 归档失败。 */
    FAILED,

    /** 无待归档数据已跳过。 */
    SKIPPED
}
