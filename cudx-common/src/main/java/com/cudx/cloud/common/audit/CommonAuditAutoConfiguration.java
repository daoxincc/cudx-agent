package com.cudx.cloud.common.audit;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

import java.net.URI;

/**
 * 面向所有 Servlet 微服务的共享审计上报器自动装配。
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CommonAuditAutoConfiguration {

    /**
     * 注册统一审计异步上报器 Bean。
     *
     * @param restClientBuilderProvider 可选的 RestClient 构建器提供者
     * @param enabled                   是否开启审计上报开关
     * @param serviceUrl                审计服务访问地址
     * @param applicationName           当前微服务应用名
     * @return 审计异步上报器实例
     */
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
        // 若配置的是直连地址（含端口、localhost 或 IP），必须使用普通 RestClient，
        // 避免误拿到业务服务的 @LoadBalanced RestClient.Builder 导致将 localhost 当成 Nacos 服务名解析失败
        RestClient.Builder builder = isDirectHost(serviceUrl)
                ? RestClient.builder()
                : restClientBuilderProvider.getIfAvailable(RestClient::builder);
        RestClient client = builder.clone().baseUrl(serviceUrl).build();
        return new AuditReporter(client, effectiveEnabled);
    }

    /**
     * 判断目标地址是否为直连主机（含显式端口、localhost 或 IPv4 地址）。
     *
     * @param serviceUrl 服务地址
     * @return 直连地址返回 {@code true}，否则返回 {@code false}
     */
    private boolean isDirectHost(String serviceUrl) {
        try {
            URI uri = URI.create(serviceUrl);
            String host = uri.getHost();
            return uri.getPort() > 0
                    || "localhost".equalsIgnoreCase(host)
                    || (host != null && host.matches("\\d+\\.\\d+\\.\\d+\\.\\d+"));
        } catch (Exception ignored) {
            return true;
        }
    }
}
