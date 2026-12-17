package com.cudx.cloud.api.job.enums;

/**
 * 定时任务执行结果状态枚举。
 */
public enum JobHandleStatus {

    /** 已下发等待执行器回调。 */
    WAITING,

    /** 执行器运行中。 */
    RUNNING,

    /** 执行成功。 */
    SUCCESS,

    /** 执行失败。 */
    FAILED,

    /** 执行超时。 */
    TIMEOUT,

    /** 已被人工终止。 */
    KILLED
}
