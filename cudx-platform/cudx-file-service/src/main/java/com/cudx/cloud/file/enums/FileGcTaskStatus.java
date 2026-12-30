package com.cudx.cloud.file.enums;

/**
 * 对象存储延迟物理清理（GC）任务状态枚举。
 */
public enum FileGcTaskStatus {

    /** 待处理（等待调度认领或退避后重试）。 */
    PENDING,

    /** 处理中（已被调度实例持租约认领执行）。 */
    PROCESSING,

    /** 已完成（物理对象已清理，或存在活跃引用无需清理）。 */
    DONE,

    /** 执行失败（超过最大重试次数，终止自动重试）。 */
    FAILED
}
