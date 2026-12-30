package com.cudx.cloud.common.audit;

/**
 * 审计数据快照字段级变更类型枚举。
 */
public enum AuditDiffChangeType {

    /** 新增字段。 */
    ADDED,

    /** 移除字段。 */
    REMOVED,

    /** 修改字段值。 */
    MODIFIED
}
