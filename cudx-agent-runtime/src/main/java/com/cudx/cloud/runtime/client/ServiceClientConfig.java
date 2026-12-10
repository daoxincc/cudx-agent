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

    @Bean
    public PlatformAdminHttpClient platformAdminHttpClient(RestClient.Builder loadBalancedRestClientBuilder) {
        return createClient(loadBalancedRestClientBuilder, "http://cudx-platform-admin", PlatformAdminHttpClient.class);
    }

    @Bean
    public SystemRbacHttpClient systemRbacHttpClient(RestClient.Builder loadBalancedRestClientBuilder) {
        return createClient(loadBalancedRestClientBuilder, "http://cudx-system-service", SystemRbacHttpClient.class);
    }

    @Bean
    public RetrievalHttpClient retrievalHttpClient(RestClient.Builder loadBalancedRestClientBuilder) {
        return createClient(loadBalancedRestClientBuilder, "http://cudx-retrieval-service", RetrievalHttpClient.class);
    }

    private <T> T createClient(RestClient.Builder loadBalancedBuilder, String serviceBaseUrl, Class<T> clientType) {
        RestClient client = loadBalancedBuilder.clone().baseUrl(serviceBaseUrl).build();
        HttpServiceProxyFactory factory = HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(client))
                .build();
        return factory.createClient(clientType);
    }
}
