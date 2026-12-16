package com.cudx.cloud.api.job.model;

/**
 * 定时任务处理器标准返回值。
 *
 * @param ok      是否执行成功
 * @param message 执行摘要或失败说明
 */
public record JobResult(boolean ok, String message) {

    /**
     * 构造默认成功结果。
     *
     * @return 成功结果
     */
    public static JobResult success() {
        return new JobResult(true, "执行成功");
    }

    /**
     * 构造带摘要消息的成功结果。
     *
     * @param message 执行摘要
     * @return 成功结果
     */
    public static JobResult success(String message) {
        return new JobResult(true, message != null ? message : "执行成功");
    }

    /**
     * 构造失败结果。
     *
     * @param message 失败原因
     * @return 失败结果
     */
    public static JobResult fail(String message) {
        return new JobResult(false, message != null ? message : "执行失败");
    }
}
