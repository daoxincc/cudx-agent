package com.cudx.cloud.api.job.config;

import com.cudx.cloud.api.job.client.JobCallbackClient;
import com.cudx.cloud.api.job.executor.CudxJobExecutorController;
import com.cudx.cloud.api.job.executor.JobCallbackSink;
import com.cudx.cloud.api.job.executor.JobExecutionEngine;
import com.cudx.cloud.api.job.executor.JobHandlerRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 定时任务执行器自动装配类。
 * <p>
 * 仅在 Servlet Web 微服务中生效；自动注册 {@link JobHandlerRegistry}、{@link JobExecutionEngine}
 * 与 {@link CudxJobExecutorController}。
 */
@AutoConfiguration
@EnableConfigurationProperties(CudxJobExecutorProperties.class)
@ConditionalOnProperty(prefix = "cudx.job.executor", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CudxJobExecutorAutoConfiguration {

    /**
     * 注册 {@code @CudxJob} 处理器扫描与注册表。
     *
     * @return 处理器注册表
     */
    @Bean
    @ConditionalOnMissingBean
    public JobHandlerRegistry jobHandlerRegistry() {
        return new JobHandlerRegistry();
    }

    /**
     * 注册默认的远端 HTTP 回调接收器（若调度中心自身未提供本地实现）。
     *
     * @param callbackClientProvider 声明式回调客户端提供者
     * @param properties             执行器配置属性
     * @return 回调接收器
     */
    @Bean
    @ConditionalOnMissingBean
    public JobCallbackSink remoteJobCallbackSink(
            ObjectProvider<JobCallbackClient> callbackClientProvider,
            CudxJobExecutorProperties properties
    ) {
        return request -> {
            JobCallbackClient client = callbackClientProvider.getIfAvailable();
            if (client != null) {
                client.reportCallback(properties.getAccessToken(), request);
            }
        };
    }

    /**
     * 注册虚拟线程任务执行引擎。
     *
     * @param registry     处理器注册表
     * @param callbackSink 回调接收器
     * @return 任务执行引擎
     */
    @Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean
    public JobExecutionEngine jobExecutionEngine(JobHandlerRegistry registry, JobCallbackSink callbackSink) {
        return new JobExecutionEngine(registry, callbackSink);
    }

    /**
     * 注册执行器内部 HTTP 控制器。
     *
     * @param executionEngine 执行引擎
     * @param handlerRegistry 处理器注册表
     * @param properties      执行器配置属性
     * @return 执行器内部控制器
     */
    @Bean
    @ConditionalOnMissingBean
    public CudxJobExecutorController cudxJobExecutorController(
            JobExecutionEngine executionEngine,
            JobHandlerRegistry handlerRegistry,
            CudxJobExecutorProperties properties
    ) {
        return new CudxJobExecutorController(executionEngine, handlerRegistry, properties);
    }
}
