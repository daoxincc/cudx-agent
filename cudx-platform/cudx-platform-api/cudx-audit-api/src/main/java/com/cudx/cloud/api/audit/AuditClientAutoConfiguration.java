package com.cudx.cloud.api.audit;

import com.cudx.cloud.api.audit.client.AuditInternalClient;
import com.cudx.cloud.common.config.ServiceClientConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

/**
 * 面向所有 Servlet 微服务的共享审计上报器自动装配。
 * <p>
 * {@link AuditInternalClient} 由 {@code cudx-common} 中的 {@link ServiceClientConfig} 统一通过
 * {@code @ImportHttpServices(group = "internal-services", basePackages = "com.cudx.cloud.**.client")}
 * 扫描并挂载 LoadBalancer，此处直接注入该客户端并装配异步上报器。
 */
@AutoConfiguration(after = ServiceClientConfig.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AuditClientAutoConfiguration {

    /**
     * 自动装配共享异步审计上报器（审计服务自身自动禁用远端上报以避免递归）。
     *
     * @param auditInternalClient 声明式审计内部上报客户端
     * @param enabled             是否启用审计上报
     * @param applicationName     当前微服务名称
     * @return 审计上报器实例
     */
    @Bean
    @ConditionalOnBean(AuditInternalClient.class)
    @ConditionalOnMissingBean
    public AuditReporter auditReporter(
            AuditInternalClient auditInternalClient,
            @Value("${cudx.audit.enabled:true}") boolean enabled,
            @Value("${spring.application.name:}") String applicationName
    ) {
        boolean effectiveEnabled = enabled && !"cudx-audit-service".equalsIgnoreCase(applicationName);
        return new AuditReporter(auditInternalClient, effectiveEnabled);
    }
}
