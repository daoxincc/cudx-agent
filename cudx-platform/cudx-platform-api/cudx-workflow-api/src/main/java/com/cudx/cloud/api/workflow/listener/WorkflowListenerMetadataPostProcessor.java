package com.cudx.cloud.api.workflow.listener;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * 工作流业务监听器服务注册元数据自动注入器。
 * <p>
 * 当微服务引入 {@code cudx-workflow-api} 且未关闭 {@code cudx.workflow.listener.enabled} 时，
 * 自动向服务发现元数据写入 {@code cudx-workflow-listener=true}，
 * 以便工作流调度引擎精准识别已接入监听器的业务微服务，避免向未接入服务发起无效探测请求。
 */
public class WorkflowListenerMetadataPostProcessor implements EnvironmentPostProcessor {

    /**
     * 服务注册元数据键：标识该实例已启用工作流业务监听器端点。
     */
    public static final String LISTENER_METADATA_KEY = "cudx-workflow-listener";

    private static final String PROPERTY_SOURCE_NAME = "cudxWorkflowListenerDefaults";
    private static final String DISCOVERY_METADATA_PROPERTY =
            "spring.cloud.nacos.discovery.metadata." + LISTENER_METADATA_KEY;

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Boolean enabled = environment.getProperty("cudx.workflow.listener.enabled", Boolean.class, Boolean.TRUE);
        if (!Boolean.TRUE.equals(enabled)) {
            return;
        }
        if (environment.containsProperty(DISCOVERY_METADATA_PROPERTY)) {
            return;
        }
        environment.getPropertySources().addLast(
                new MapPropertySource(PROPERTY_SOURCE_NAME, Map.of(DISCOVERY_METADATA_PROPERTY, "true"))
        );
    }
}
