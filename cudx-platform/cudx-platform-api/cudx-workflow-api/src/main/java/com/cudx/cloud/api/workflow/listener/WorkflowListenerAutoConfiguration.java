package com.cudx.cloud.api.workflow.listener;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.DispatcherServlet;

import java.util.List;

/**
 * 工作流业务监听器 SDK 自动装配配置。
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(DispatcherServlet.class)
@ConditionalOnProperty(prefix = "cudx.workflow.listener", name = "enabled", havingValue = "true", matchIfMissing = true)
public class WorkflowListenerAutoConfiguration {

    @Bean
    public WorkflowListenerEndpointController workflowListenerEndpointController(
            List<WorkflowEventListener> listeners
    ) {
        return new WorkflowListenerEndpointController(listeners);
    }
}
