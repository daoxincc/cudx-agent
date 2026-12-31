package com.cudx.cloud.job.config;

import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.job.executor.JobCallbackSink;
import com.cudx.cloud.job.service.JobLogService;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 调度中心本地任务回调配置。
 * <p>
 * 覆盖 {@code cudx-job-api} 默认的远端 HTTP 回调实现，使 {@code cudx-job-service} 自身托管的
 * {@code @CudxJob} 任务直接本地更新日志表，避免经由 Nacos 自调产生回环开销。
 */
@Configuration
// 禁用本地执行器时，远程派发和回调仍需绑定共享配置。
@EnableConfigurationProperties(CudxJobExecutorProperties.class)
public class JobLocalCallbackConfig {

    /**
     * 注册调度中心本地回调接收器。
     *
     * @param jobLogService 任务执行日志服务
     * @return 本地回调接收器
     */
    @Bean
    public JobCallbackSink localJobCallbackSink(JobLogService jobLogService) {
        return jobLogService::handleCallback;
    }
}
