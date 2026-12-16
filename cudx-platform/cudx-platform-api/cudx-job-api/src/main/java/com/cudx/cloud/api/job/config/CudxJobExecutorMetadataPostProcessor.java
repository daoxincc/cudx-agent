package com.cudx.cloud.api.job.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * 定时任务执行器服务注册元数据自动注入器。
 * <p>
 * 当微服务引入 {@code cudx-job-api} 且未关闭 {@code cudx.job.executor.enabled} 时，
 * 自动向 Nacos 服务发现元数据写入 {@code cudx-job-executor=true}，
 * 以便调度中心精准识别已接入执行器的微服务，避免向未接入的业务服务发起无效探测请求。
 */
public class CudxJobExecutorMetadataPostProcessor implements EnvironmentPostProcessor {

    /**
     * 服务注册元数据键：标识该实例已启用 CUDX 定时任务执行器端点。
     */
    public static final String EXECUTOR_METADATA_KEY = "cudx-job-executor";

    private static final String PROPERTY_SOURCE_NAME = "cudxJobExecutorDefaults";
    private static final String NACOS_METADATA_PROPERTY =
            "spring.cloud.nacos.discovery.metadata." + EXECUTOR_METADATA_KEY;

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Boolean enabled = environment.getProperty("cudx.job.executor.enabled", Boolean.class, Boolean.TRUE);
        if (!Boolean.TRUE.equals(enabled)) {
            return;
        }
        if (environment.containsProperty(NACOS_METADATA_PROPERTY)) {
            return;
        }
        environment.getPropertySources().addLast(
                new MapPropertySource(PROPERTY_SOURCE_NAME, Map.of(NACOS_METADATA_PROPERTY, "true"))
        );
    }
}
