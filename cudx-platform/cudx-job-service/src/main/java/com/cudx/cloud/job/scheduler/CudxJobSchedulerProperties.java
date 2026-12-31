package com.cudx.cloud.job.scheduler;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 定时任务调度引擎配置属性（{@code cudx.job.scheduler.*}）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "cudx.job.scheduler")
public class CudxJobSchedulerProperties {

    /**
     * 是否开启本实例的自动调度扫描（默认开启）。
     */
    private boolean enabled = true;

    /**
     * 预读时间窗口（秒），提前抢占未来 N 秒内到期的任务。
     */
    private int preReadSeconds = 5;

    /**
     * 单次预读最大抢占任务数。
     */
    private int batchSize = 100;

    /**
     * 超时日志巡检周期（秒）。
     */
    private int timeoutCheckSeconds = 30;

    /**
     * 无到期任务时的最大自适应休眠时长（秒），用于降低空闲期轮询数据库压力。
     */
    private int maxIdleSleepSeconds = 15;

    /** 普通执行器派发并发上限。 */
    private int dispatchConcurrency = 32;
    /** 同步 HTTP 调用并发上限。 */
    private int httpConcurrency = 8;
    /** 重试派发并发上限。 */
    private int retryConcurrency = 8;
}
