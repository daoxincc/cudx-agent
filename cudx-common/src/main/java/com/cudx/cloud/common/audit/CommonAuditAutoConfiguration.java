package com.cudx.cloud.common.audit;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

/**
 * 面向所有 Servlet 微服务的共享审计上报器自动装配。
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CommonAuditAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public AuditReporter auditReporter(
            ObjectProvider<RestClient.Builder> restClientBuilderProvider,
            @Value("${cudx.audit.enabled:true}") boolean enabled,
            @Value("${cudx.audit.service-url:http://localhost:8096}") String serviceUrl,
            @Value("${spring.application.name:}") String applicationName
    ) {
        // 审计服务自身不启用远端上报，避免递归
        boolean effectiveEnabled = enabled && !"cudx-audit-service".equalsIgnoreCase(applicationName);
        RestClient.Builder builder = restClientBuilderProvider.getIfAvailable(RestClient::builder);
        RestClient client = builder.clone().baseUrl(serviceUrl).build();
        return new AuditReporter(client, effectiveEnabled);
    }
}
