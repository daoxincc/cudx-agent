package com.cudx.cloud.runtime.client;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * 声明式微服务 HTTP Interface 客户端装配配置。
 * <p>
 * 基于 Spring Boot 4 / Spring Framework 7 官方推荐的 {@code @HttpExchange} + {@code @LoadBalanced RestClient}，
 * 通过 Nacos 服务名自动进行客户端负载均衡调用。
 */
@Configuration
public class ServiceClientConfig {

    /**
     * 创建平台控制面服务（cudx-platform-admin）声明式 HTTP 客户端。
     *
     * @param loadBalancedRestClientBuilder 支持负载均衡的 RestClient 构建器
     * @return PlatformAdminHttpClient 代理实例
     */
    @Bean
    public PlatformAdminHttpClient platformAdminHttpClient(RestClient.Builder loadBalancedRestClientBuilder) {
        return createClient(loadBalancedRestClientBuilder, "http://cudx-platform-admin", PlatformAdminHttpClient.class);
    }

    /**
     * 创建系统管理 RBAC 服务（cudx-system-service）声明式 HTTP 客户端。
     *
     * @param loadBalancedRestClientBuilder 支持负载均衡的 RestClient 构建器
     * @return SystemRbacHttpClient 代理实例
     */
    @Bean
    public SystemRbacHttpClient systemRbacHttpClient(RestClient.Builder loadBalancedRestClientBuilder) {
        return createClient(loadBalancedRestClientBuilder, "http://cudx-system-service", SystemRbacHttpClient.class);
    }

    /**
     * 创建检索微服务（cudx-retrieval-service）声明式 HTTP 客户端。
     *
     * @param loadBalancedRestClientBuilder 支持负载均衡的 RestClient 构建器
     * @return RetrievalHttpClient 代理实例
     */
    @Bean
    public RetrievalHttpClient retrievalHttpClient(RestClient.Builder loadBalancedRestClientBuilder) {
        return createClient(loadBalancedRestClientBuilder, "http://cudx-retrieval-service", RetrievalHttpClient.class);
    }

    /**
     * 基于给定的服务基础地址与接口类型构建声明式 HTTP 代理客户端。
     *
     * @param loadBalancedBuilder 支持负载均衡的 RestClient 构建器
     * @param serviceBaseUrl      目标微服务基础 URL（Nacos 服务名）
     * @param clientType          声明式客户端接口类型
     * @param <T>                 客户端接口泛型
     * @return 创建好的声明式客户端代理实例
     */
    private <T> T createClient(RestClient.Builder loadBalancedBuilder, String serviceBaseUrl, Class<T> clientType) {
        RestClient client = loadBalancedBuilder.clone().baseUrl(serviceBaseUrl).build();
        HttpServiceProxyFactory factory = HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(client))
                .build();
        return factory.createClient(clientType);
    }
}
