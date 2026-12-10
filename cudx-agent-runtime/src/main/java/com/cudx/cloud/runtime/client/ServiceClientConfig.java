package com.cudx.cloud.runtime.client;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.loadbalancer.LoadBalancerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * 内部微服务声明式 HTTP 客户端配置。
 * <p>
 * 基于 Spring Boot 4 / Spring Framework 7 官方推荐的 {@code @HttpExchange} + {@code @ImportHttpServices}，
 * 通过 {@link RestClientHttpServiceGroupConfigurer} 按 Nacos 服务名分组并挂载客户端负载均衡拦截器。
 */
@Configuration
@ImportHttpServices(group = "cudx-platform-admin", types = PlatformAdminHttpClient.class)
@ImportHttpServices(group = "cudx-system-service", types = SystemRbacHttpClient.class)
@ImportHttpServices(group = "cudx-retrieval-service", types = RetrievalHttpClient.class)
public class ServiceClientConfig {

    /**
     * 为运行期依赖的 3 个内部微服务 HTTP Service 分组配置服务名基础地址与 LoadBalancer 拦截器。
     *
     * @param loadBalancerInterceptorProvider Spring Cloud LoadBalancer 拦截器提供者
     * @return RestClient 分组配置器
     */
    @Bean
    public RestClientHttpServiceGroupConfigurer runtimeHttpServiceGroupConfigurer(
            ObjectProvider<LoadBalancerInterceptor> loadBalancerInterceptorProvider
    ) {
        return groups -> groups
                .filterByName("cudx-platform-admin", "cudx-system-service", "cudx-retrieval-service")
                .forEachClient((group, builder) -> {
                    builder.baseUrl("http://" + group.name());
                    LoadBalancerInterceptor lb = loadBalancerInterceptorProvider.getIfAvailable();
                    if (lb != null) {
                        builder.requestInterceptor(lb);
                    }
                });
    }
}
