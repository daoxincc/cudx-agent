package com.cudx.cloud.job.enums;

/**
 * 定时任务调度派发状态枚举。
 */
public enum JobTriggerStatus {

    /** 待派发（日志已初始化，尚未向执行器投递）。 */
    PENDING,

    /** 派发认领中（调度中心已锁单落库，正在等待执行器投递回执）。 */
    DISPATCHING,

    /** 调度派发成功（执行器已受理或 HTTP 任务调用成功）。 */
    SUCCESS,

    /** 调度派发失败（无可用实例、连接不可达或 HTTP 任务调用失败）。 */
    FAILED,

    /** 投递结果待确认（响应超时、连接中断或认领后滞留超时，禁止自动重投）。 */
    UNKNOWN
}
