package com.cudx.cloud.job.constant;

/**
 * 定时任务启停状态数字编码常量定义。
 */
public final class JobStatusConstants {

    /** 任务已暂停/停用。 */
    public static final int STATUS_STOPPED = 0;

    /** 任务运行中/已启动。 */
    public static final int STATUS_RUNNING = 1;

    private JobStatusConstants() {
    }
}
