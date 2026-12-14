package com.cudx.cloud.common.audit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * 面向所有 Servlet 微服务的共享审计上报器自动装配。
 * <p>
 * 基于 Spring Framework 7 {@code @ImportHttpServices} 声明式注册 {@link AuditInternalHttpClient}，
 * 并通过 {@link RestClientHttpServiceGroupConfigurer} 为 {@code cudx-audit-service} 分组绑定目标地址。
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ImportHttpServices(group = "cudx-audit-service", types = AuditInternalHttpClient.class)
public class CommonAuditAutoConfiguration {

    /**
     * 为审计内部上报 HTTP Service 分组配置目标基础地址。
     *
     * @param serviceUrl 审计中心服务地址
     * @return RestClient 分组配置器
     */
    @Bean
    public RestClientHttpServiceGroupConfigurer auditHttpServiceGroupConfigurer(
            @Value("${cudx.audit.service-url:http://localhost:8096}") String serviceUrl
    ) {
        return groups -> groups
                .filterByName("cudx-audit-service")
                .forEachClient((group, builder) -> builder.baseUrl(serviceUrl));
    }

    /**
     * 自动装配共享异步审计上报器（审计服务自身自动禁用上报以避免递归）。
     *
     * @param auditInternalHttpClient 声明式审计内部上报客户端
     * @param enabled                 是否启用审计上报
     * @param applicationName         当前微服务名称
     * @return 审计上报器实例
     */
    @Bean
    @ConditionalOnMissingBean
    public AuditReporter auditReporter(
            AuditInternalHttpClient auditInternalHttpClient,
            @Value("${cudx.audit.enabled:true}") boolean enabled,
            @Value("${spring.application.name:}") String applicationName
    ) {
        // 审计服务自身不启用远端上报，避免递归
        boolean effectiveEnabled = enabled && !"cudx-audit-service".equalsIgnoreCase(applicationName);
        return new AuditReporter(auditInternalHttpClient, effectiveEnabled);
    }
}
