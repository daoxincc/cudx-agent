package com.cudx.cloud.common.web;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.http.client.autoconfigure.service.HttpServiceClientProperties;
import org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor;
import org.springframework.cloud.client.loadbalancer.LoadBalancerRestClientHttpServiceGroupConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

/**
 * Spring Cloud 2025.1.0（spring-cloud-commons 5.0.0）与 Spring Boot 4.2.0 的
 * {@code @ImportHttpServices} 兼容自动装配。
 * <p>
 * Spring Boot 4.2.0 重构了 {@link HttpServiceClientProperties}（移除了 Map 的 {@code get(Object)} 方法），
 * 导致 {@code spring-cloud-commons 5.0.0} 默认注册的 {@link LoadBalancerRestClientHttpServiceGroupConfigurer}
 * 在启动期抛出 {@link NoSuchMethodError}。本项目各微服务的 {@code @HttpExchange} 分组均已通过自定义
 * {@code RestClientHttpServiceGroupConfigurer} 显式配置基础地址与负载均衡拦截器，因此在此提供空操作
 * 替代 Bean，既消除版本兼容异常，也避免默认配置器误拦截直连客户端（如本地审计服务）。
 */
@AutoConfiguration(beforeName = "org.springframework.cloud.client.loadbalancer.LoadBalancerAutoConfiguration")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass({
        LoadBalancerRestClientHttpServiceGroupConfigurer.class,
        DeferringLoadBalancerInterceptor.class,
        HttpServiceClientProperties.class
})
public class LoadBalancerHttpServiceCompatAutoConfiguration {

    /**
     * 注册空操作的 {@link LoadBalancerRestClientHttpServiceGroupConfigurer} 替代 Bean，
     * 阻止 Spring Cloud 5.0.0 默认配置器在 Spring Boot 4.2.0 下触发 {@link NoSuchMethodError}。
     *
     * @param interceptorProvider 延迟负载均衡拦截器提供者
     * @param propertiesProvider  HTTP Service 客户端配置属性提供者
     * @return 兼容替代配置器实例
     */
    @Bean
    @ConditionalOnMissingBean(LoadBalancerRestClientHttpServiceGroupConfigurer.class)
    public LoadBalancerRestClientHttpServiceGroupConfigurer loadBalancerRestClientHttpServiceGroupConfigurer(
            ObjectProvider<DeferringLoadBalancerInterceptor> interceptorProvider,
            ObjectProvider<HttpServiceClientProperties> propertiesProvider
    ) {
        return new NoOpLoadBalancerRestClientHttpServiceGroupConfigurer(
                interceptorProvider,
                propertiesProvider.getIfAvailable()
        );
    }

    /**
     * 兼容 Spring Boot 4.2.0 的空操作 HTTP Service 分组配置器实现。
     */
    private static final class NoOpLoadBalancerRestClientHttpServiceGroupConfigurer
            extends LoadBalancerRestClientHttpServiceGroupConfigurer {

        /**
         * 构造空操作配置器。
         *
         * @param interceptorProvider 延迟负载均衡拦截器提供者
         * @param properties          HTTP Service 客户端配置属性
         */
        private NoOpLoadBalancerRestClientHttpServiceGroupConfigurer(
                ObjectProvider<DeferringLoadBalancerInterceptor> interceptorProvider,
                HttpServiceClientProperties properties
        ) {
            super(interceptorProvider, properties);
        }

        /**
         * 跳过旧版 Spring Cloud 对 {@link HttpServiceClientProperties#get} 的不兼容调用，
         * 由各业务模块自身的 {@code RestClientHttpServiceGroupConfigurer} 显式管理路由与负载均衡。
         *
         * @param groups HTTP Service 分组集合
         */
        @Override
        public void configureGroups(Groups<RestClient.Builder> groups) {
            // 显式交由各服务的 RestClientHttpServiceGroupConfigurer 处理
        }
    }
}
